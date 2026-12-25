package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginSearchType
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginVersionedInstallTransactionTest {

    private lateinit var filesRootDir: File
    private lateinit var cacheRootDir: File
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var cookieRegistry: PluginCookieJarRegistry
    private lateinit var varsStore: PluginUserVariablesStore
    private lateinit var encryptedStorage: PluginEncryptedStorage
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var rawEngine: InProcessQuickJsEngine
    private lateinit var trackingEngine: RecordingPluginJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var lxAdapter: LxEnhancerAdapter
    private lateinit var authCoordinator: PluginAuthCoordinator
    private lateinit var snapshotStore: PluginSnapshotCacheStore
    private lateinit var manager: DefaultPluginManager

    private val nowMs = AtomicLong(1_790_000_000_000L)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        filesRootDir = Files.createTempDirectory("versioned_install_files_").toFile()
        cacheRootDir = Files.createTempDirectory("versioned_install_cache_").toFile()
        fileStore = PluginEncryptedFileStore(rootDir = filesRootDir, cipher = AesGcmJvmPluginSecretCipher())
        cookieRegistry = PluginCookieJarRegistry(fileStore)
        varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        rawEngine = InProcessQuickJsEngine(httpProxy = httpProxy)
        trackingEngine = RecordingPluginJsEngine(rawEngine)
        mfAdapter = MusicFreePluginAdapter(
            jsEngine = trackingEngine,
            encryptedStorage = encryptedStorage,
            hostVersionProvider = { "2.0.36" },
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = trackingEngine,
            encryptedStorage = encryptedStorage,
        )
        authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
        )
        snapshotStore = PluginSnapshotCacheStore(
            rootDir = File(cacheRootDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
        )
        manager = newManager()
    }

    @After
    fun tearDown() {
        rawEngine.close()
        filesRootDir.deleteRecursively()
        cacheRootDir.deleteRecursively()
    }

    private fun newManager(): DefaultPluginManager = DefaultPluginManager(
        fileStore = fileStore,
        jsEngine = trackingEngine,
        httpProxy = httpProxy,
        musicFreeAdapter = mfAdapter,
        lxEnhancerAdapter = lxAdapter,
        authCoordinator = authCoordinator,
        snapshotCacheStore = snapshotStore,
        encryptedStorage = encryptedStorage,
        clockMs = nowMs::get,
    )

    @Test
    fun `normal install and update commit versioned revisions, populate contentSha256, and sweep old revisions`() =
        runBlocking {
            val jsPreviewV1 = manager.previewPluginFromSource(buildPrimaryJs("Atomic JS", "1.0.0", "tag_v1")).getOrThrow()
            val jsV1 = manager.confirmInstallPlugin(jsPreviewV1).getOrThrow().plugin
            assertEquals(jsPreviewV1.sha256Digest, jsV1.contentSha256)

            val scriptDir = File(filesRootDir, "scripts/${jsV1.pluginId}")
            val jsRevsAfterV1 = scriptDir.listFiles().orEmpty().map { it.name }
            assertEquals(1, jsRevsAfterV1.size)
            assertTrue(jsRevsAfterV1.single().startsWith("rev-"))
            assertFalse(File(filesRootDir, "scripts/${jsV1.pluginId}.js").exists())

            nowMs.addAndGet(1_000L)
            val jsPreviewV2 = manager.previewPluginFromSource(buildPrimaryJs("Atomic JS", "2.0.0", "tag_v2")).getOrThrow()
            val jsV2 = manager.confirmInstallPlugin(jsPreviewV2).getOrThrow().plugin
            assertEquals(jsPreviewV2.sha256Digest, jsV2.contentSha256)
            assertNotEquals(jsV1.contentSha256, jsV2.contentSha256)

            val jsRevsAfterV2 = scriptDir.listFiles().orEmpty().map { it.name }
            assertEquals(1, jsRevsAfterV2.size)
            assertNotEquals(jsRevsAfterV1.single(), jsRevsAfterV2.single())

            val zipV1Preview = manager.previewPluginFromBytes(
                buildZipPackage("atomic_zip", "Atomic Zip", "1.0.0", "zip_v1"),
                fileName = "atomic_zip.zip",
            ).getOrThrow()
            val zipV1 = manager.confirmInstallPlugin(zipV1Preview).getOrThrow().plugin
            assertEquals(zipV1Preview.sha256Digest, zipV1.contentSha256)
            val pkgDir = File(filesRootDir, "packages/${zipV1.pluginId}")
            val pkgRevsAfterV1 = pkgDir.listFiles().orEmpty().map { it.name }
            assertEquals(1, pkgRevsAfterV1.size)
            assertTrue(pkgRevsAfterV1.single().startsWith("rev-"))

            nowMs.addAndGet(1_000L)
            val zipV2Preview = manager.previewPluginFromBytes(
                buildZipPackage("atomic_zip", "Atomic Zip", "2.0.0", "zip_v2"),
                fileName = "atomic_zip.zip",
            ).getOrThrow()
            val zipV2 = manager.confirmInstallPlugin(zipV2Preview).getOrThrow().plugin
            assertEquals(zipV2Preview.sha256Digest, zipV2.contentSha256)
            val pkgRevsAfterV2 = pkgDir.listFiles().orEmpty().map { it.name }
            assertEquals(1, pkgRevsAfterV2.size)
            assertNotEquals(pkgRevsAfterV1.single(), pkgRevsAfterV2.single())

            val coldManager = newManager()
            val bootedJs = coldManager.installedPlugins.value.first { it.pluginId == jsV2.pluginId }
            val bootedZip = coldManager.installedPlugins.value.first { it.pluginId == zipV2.pluginId }
            assertEquals(jsPreviewV2.sha256Digest, bootedJs.contentSha256)
            assertEquals(zipV2Preview.sha256Digest, bootedZip.contentSha256)
            assertEquals("tag_v2:q", coldManager.search(bootedJs.serverId, "q", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
            assertEquals("zip_v2:q", coldManager.search(bootedZip.serverId, "q", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
        }

    @Test
    fun `simulated crash before registry commit keeps old version intact and sweeps orphaned revision on boot`() =
        runBlocking {
            val jsV1 = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildPrimaryJs("CrashBefore JS", "1.0.0", "stable_v1")).getOrThrow(),
            ).getOrThrow().plugin
            val zipV1 = manager.confirmInstallPlugin(
                manager.previewPluginFromBytes(
                    buildZipPackage("crash_before_zip", "CrashBefore Zip", "1.0.0", "stable_zip_v1"),
                    fileName = "crash_before_zip.zip",
                ).getOrThrow(),
            ).getOrThrow().plugin

            // Stage v2 directly onto disk WITHOUT committing registry.json (simulating SIGKILL before registry rename).
            val tx = PluginVersionedInstallTransaction(fileStore = fileStore, json = json, clockMs = nowMs::get)
            val stagedJsV2 = tx.stageAndValidate(
                manager.previewPluginFromSource(buildPrimaryJs("CrashBefore JS", "2.0.0", "uncommitted_v2")).getOrThrow(),
            )
            val stagedZipV2 = tx.stageAndValidate(
                manager.previewPluginFromBytes(
                    buildZipPackage("crash_before_zip", "CrashBefore Zip", "2.0.0", "uncommitted_zip_v2"),
                    fileName = "crash_before_zip.zip",
                ).getOrThrow(),
            )
            val stagedUnknown = tx.stageAndValidate(
                manager.previewPluginFromSource(buildPrimaryJs("NeverCommitted", "1.0.0", "ghost")).getOrThrow(),
            )

            assertTrue(File(filesRootDir, "scripts/${jsV1.pluginId}/${stagedJsV2.revision}.js").isFile)
            assertTrue(File(filesRootDir, "packages/${zipV1.pluginId}/${stagedZipV2.revision}").isDirectory)
            assertTrue(File(filesRootDir, "scripts/${stagedUnknown.pluginId}/${stagedUnknown.revision}.js").isFile)

            // Reboot: boot recovery must preserve v1 and sweep all uncommitted rev-* leftovers.
            val recovered = newManager()
            assertEquals(2, recovered.installedPlugins.value.size)
            assertFalse(File(filesRootDir, "scripts/${jsV1.pluginId}/${stagedJsV2.revision}.js").exists())
            assertFalse(File(filesRootDir, "packages/${zipV1.pluginId}/${stagedZipV2.revision}").exists())
            assertFalse(File(filesRootDir, "scripts/${stagedUnknown.pluginId}").exists())

            assertEquals("stable_v1:ok", recovered.search(jsV1.serverId, "ok", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
            assertEquals("stable_zip_v1:ok", recovered.search(zipV1.serverId, "ok", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
        }

    @Test
    fun `simulated crash after registry commit runs new version and sweeps superseded revision on boot`() =
        runBlocking {
            val jsV1 = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildPrimaryJs("CrashAfter JS", "1.0.0", "old_v1")).getOrThrow(),
            ).getOrThrow().plugin
            val zipV1 = manager.confirmInstallPlugin(
                manager.previewPluginFromBytes(
                    buildZipPackage("crash_after_zip", "CrashAfter Zip", "1.0.0", "old_zip_v1"),
                    fileName = "crash_after_zip.zip",
                ).getOrThrow(),
            ).getOrThrow().plugin

            val oldJsRevFile = File(filesRootDir, "scripts/${jsV1.pluginId}").listFiles().orEmpty().single()
            val oldZipRevDir = File(filesRootDir, "packages/${zipV1.pluginId}").listFiles().orEmpty().single()

            // Stage v2 and commit registry.json WITHOUT running post-commit sweep (simulating SIGKILL right after rename).
            nowMs.addAndGet(5_000L)
            val tx = PluginVersionedInstallTransaction(fileStore = fileStore, json = json, clockMs = nowMs::get)
            val jsV2Preview = manager.previewPluginFromSource(buildPrimaryJs("CrashAfter JS", "2.0.0", "new_v2")).getOrThrow()
            val zipV2Preview = manager.previewPluginFromBytes(
                buildZipPackage("crash_after_zip", "CrashAfter Zip", "2.0.0", "new_zip_v2"),
                fileName = "crash_after_zip.zip",
            ).getOrThrow()
            val stagedJsV2 = tx.stageAndValidate(jsV2Preview)
            val stagedZipV2 = tx.stageAndValidate(zipV2Preview)

            rewriteRegistryRevisions(
                mapOf(
                    jsV1.pluginId to Triple(stagedJsV2.revision, "2.0.0", jsV2Preview.sha256Digest),
                    zipV1.pluginId to Triple(stagedZipV2.revision, "2.0.0", zipV2Preview.sha256Digest),
                ),
            )
            assertTrue(oldJsRevFile.isFile)
            assertTrue(oldZipRevDir.isDirectory)

            val recovered = newManager()
            assertFalse("Superseded JS revision must be swept on boot", oldJsRevFile.exists())
            assertFalse("Superseded ZIP revision must be swept on boot", oldZipRevDir.exists())
            assertTrue(File(filesRootDir, "scripts/${jsV1.pluginId}/${stagedJsV2.revision}.js").isFile)
            assertTrue(File(filesRootDir, "packages/${zipV1.pluginId}/${stagedZipV2.revision}").isDirectory)

            val bootedJs = recovered.installedPlugins.value.first { it.pluginId == jsV1.pluginId }
            val bootedZip = recovered.installedPlugins.value.first { it.pluginId == zipV1.pluginId }
            assertEquals(jsV2Preview.sha256Digest, bootedJs.contentSha256)
            assertEquals(zipV2Preview.sha256Digest, bootedZip.contentSha256)
            assertEquals("new_v2:ok", recovered.search(bootedJs.serverId, "ok", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
            assertEquals("new_zip_v2:ok", recovered.search(bootedZip.serverId, "ok", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
        }

    @Test
    fun `legacy unversioned plugins hydrate cleanly, sweep orphan revisions, and migrate to versioned on update`() =
        runBlocking {
            val legacyJsId = "legacy_single_js"
            val legacyJsCode = buildPrimaryJs("Legacy Single JS", "1.0.0", "legacy_js_ok")
            fileStore.writePlainText("scripts/$legacyJsId.js", legacyJsCode)

            val legacyZipId = "legacy_zip_pkg"
            val legacyZipBytes = buildZipPackage(legacyZipId, "Legacy Zip", "1.0.0", "legacy_zip_ok")
            val extracted = PluginZipExtractor.extractFromZipBytes(legacyZipBytes)
            for ((rel, content) in extracted.modules) {
                fileStore.writePlainText("packages/$legacyZipId/$rel", content)
            }
            val legacyIndex = PersistedPackageIndexDto(
                entryModulePath = extracted.entryModulePath,
                modulePaths = extracted.modules.keys.sorted(),
                localeLangs = extracted.locales.keys.sorted(),
                fileCount = extracted.fileCount,
            )
            fileStore.writePlainText(
                "packages/$legacyZipId/package_index.json",
                json.encodeToString(PersistedPackageIndexDto.serializer(), legacyIndex),
            )

            // Plant orphan uncommitted rev-* leftovers alongside legacy plugins.
            fileStore.writePlainText("scripts/$legacyJsId/rev-orphan-1.js", "module.exports = {};")
            fileStore.writePlainText("packages/$legacyZipId/rev-orphan-2/index.js", "module.exports = {};")

            // Write legacy v5 registry.json with NO activeRevision and NO contentSha256.
            val legacyRegistry = """
                {
                  "version": 5,
                  "plugins": [
                    {
                      "pluginId": "$legacyJsId",
                      "name": "Legacy Single JS",
                      "version": "1.0.0",
                      "kind": "PRIMARY",
                      "enabled": true,
                      "packageFormat": "SINGLE_JS",
                      "supportedSearchTypes": ["SONG"]
                    },
                    {
                      "pluginId": "$legacyZipId",
                      "name": "Legacy Zip",
                      "version": "1.0.0",
                      "kind": "PRIMARY",
                      "enabled": true,
                      "packageFormat": "ZIP_PACKAGE",
                      "packageFileCount": 3,
                      "supportedSearchTypes": ["SONG"]
                    }
                  ]
                }
            """.trimIndent()
            fileStore.writePlainText("registry.json", legacyRegistry)

            val booted = newManager()
            assertEquals(2, booted.installedPlugins.value.size)
            assertTrue(File(filesRootDir, "scripts/$legacyJsId.js").isFile)
            assertTrue(File(filesRootDir, "packages/$legacyZipId/package_index.json").isFile)
            assertFalse(File(filesRootDir, "scripts/$legacyJsId/rev-orphan-1.js").exists())
            assertFalse(File(filesRootDir, "packages/$legacyZipId/rev-orphan-2").exists())

            val bootedJs = booted.installedPlugins.value.first { it.pluginId == legacyJsId }
            val bootedZip = booted.installedPlugins.value.first { it.pluginId == legacyZipId }
            assertEquals(MusicFreePluginAdapter.sha256Hex(legacyJsCode.trim()), bootedJs.contentSha256)
            assertNotNull(bootedZip.contentSha256)
            assertEquals("legacy_js_ok:test", booted.search(bootedJs.serverId, "test", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
            assertEquals("legacy_zip_ok:test", booted.search(bootedZip.serverId, "test", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)

            // Upgrading legacy plugin transitions to versioned revision and sweeps legacy unversioned files.
            val upgradedZip = booted.confirmInstallPlugin(
                booted.previewPluginFromBytes(
                    buildZipPackage(legacyZipId, "Legacy Zip", "2.0.0", "migrated_zip_v2"),
                    fileName = "legacy_zip_pkg.zip",
                ).getOrThrow(),
            ).getOrThrow().plugin
            assertFalse(File(filesRootDir, "packages/$legacyZipId/package_index.json").exists())
            assertEquals("migrated_zip_v2:test", booted.search(upgradedZip.serverId, "test", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
        }

    @Test
    fun `preserveExistingSrcUrl option controls whether local update keeps existing remote srcUrl`() =
        runBlocking {
            val remoteUrl = "https://plugins.example.com/demo.js"
            val v1Preview = manager.previewPluginFromSource(
                buildPrimaryJs("SrcUrl Test", "1.0.0", "v1"),
                srcUrl = remoteUrl,
            ).getOrThrow()
            val v1 = manager.confirmInstallPlugin(v1Preview).getOrThrow().plugin
            assertEquals(remoteUrl, v1.srcUrl)

            val localV2Preview = manager.previewPluginFromSource(
                buildPrimaryJs("SrcUrl Test", "1.1.0", "v2"),
                srcUrl = null,
            ).getOrThrow()
            val preserved = manager.confirmInstallPlugin(
                localV2Preview,
                PluginInstallOptions(preserveExistingSrcUrl = true),
            ).getOrThrow().plugin
            assertEquals(remoteUrl, preserved.srcUrl)

            val localV3Preview = manager.previewPluginFromSource(
                buildPrimaryJs("SrcUrl Test", "1.2.0", "v3"),
                srcUrl = null,
            ).getOrThrow()
            val cleared = manager.confirmInstallPlugin(
                localV3Preview,
                PluginInstallOptions(preserveExistingSrcUrl = false),
            ).getOrThrow().plugin
            assertNull(cleared.srcUrl)
        }

    @Test
    fun `lxEnhancerInfo enabled state is preserved across updates`() =
        runBlocking {
            val lxV1Preview = manager.previewPluginFromSource(buildLxEnhancerJs("1.0.0")).getOrThrow()
            val lxV1 = manager.confirmInstallPlugin(lxV1Preview).getOrThrow().plugin
            assertTrue(lxV1.enabled)
            assertEquals(true, lxV1.lxEnhancerInfo?.enabled)

            manager.setPluginEnabled(lxV1.pluginId, enabled = false).getOrThrow()
            val disabled = manager.installedPlugins.value.first { it.pluginId == lxV1.pluginId }
            assertFalse(disabled.enabled)
            assertEquals(false, disabled.lxEnhancerInfo?.enabled)

            val lxV2Preview = manager.previewPluginFromSource(buildLxEnhancerJs("2.0.0")).getOrThrow()
            val lxV2 = manager.confirmInstallPlugin(lxV2Preview).getOrThrow().plugin
            assertFalse(lxV2.enabled)
            assertEquals(false, lxV2.lxEnhancerInfo?.enabled)
        }

    @Test
    fun `same-version content update cancels running plugin tasks and clears SWR snapshot cache`() =
        runBlocking {
            val previewV1 = manager.previewPluginFromSource(buildPrimaryJs("HotReload JS", "1.0.0", "build_a")).getOrThrow()
            val installedV1 = manager.confirmInstallPlugin(previewV1).getOrThrow().plugin

            manager.saveHomeFeedSnapshot(
                installedV1.serverId,
                PluginHomeShelfFeed(
                    sections = persistentListOf(
                        PluginHomeShelfSection(id = "s1", title = "Stale Shelf", items = persistentListOf()),
                    ),
                ),
            )
            assertNotNull(manager.loadHomeFeedSnapshot(installedV1.serverId))
            trackingEngine.cancelledPluginIds.clear()

            // Reinstall with SAME version "1.0.0" but modified JS content ("build_b").
            val previewV1b = manager.previewPluginFromSource(buildPrimaryJs("HotReload JS", "1.0.0", "build_b")).getOrThrow()
            assertNotEquals(previewV1.sha256Digest, previewV1b.sha256Digest)
            val installedV1b = manager.confirmInstallPlugin(previewV1b).getOrThrow().plugin

            assertTrue("Expected cancelPluginTasks called on update", installedV1.pluginId in trackingEngine.cancelledPluginIds)
            assertNull("Expected SWR snapshot cache cleared on update", manager.loadHomeFeedSnapshot(installedV1.serverId))
            assertEquals(previewV1b.sha256Digest, installedV1b.contentSha256)
            assertEquals("build_b:q", manager.search(installedV1b.serverId, "q", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
        }

    @Test
    fun `previewPluginFromBytes enforces 2 MiB JS cap and 4_25 MiB ZIP cap`() =
        runBlocking {
            val oversizedJs = ByteArray(DefaultPluginManager.MAX_SINGLE_JS_BYTES + 1) { 'a'.code.toByte() }
            val jsResult = manager.previewPluginFromBytes(oversizedJs, fileName = "huge.js")
            assertTrue(jsResult.isFailure)
            assertTrue(jsResult.exceptionOrNull()?.message.orEmpty().contains("2 MiB"))

            val oversizedZip = ByteArray(PluginZipExtractor.MAX_RAW_ZIP_BYTES + 1)
            oversizedZip[0] = 0x50
            oversizedZip[1] = 0x4B
            oversizedZip[2] = 0x03
            oversizedZip[3] = 0x04
            val zipResult = manager.previewPluginFromBytes(oversizedZip, fileName = "huge.zip")
            assertTrue(zipResult.isFailure)

            val validJsBytes = buildPrimaryJs("Small JS", "1.0.0", "ok").toByteArray(Charsets.UTF_8)
            assertTrue(manager.previewPluginFromBytes(validJsBytes, fileName = "small.js").isSuccess)
        }

    private fun rewriteRegistryRevisions(
        updates: Map<String, Triple<String, String, String>>,
    ) {
        val raw = fileStore.readPlainText("registry.json")!!
        val root = json.parseToJsonElement(raw).jsonObject
        val updatedPlugins = buildJsonArray {
            for (elem in root["plugins"]!!.jsonArray) {
                val obj = elem.jsonObject
                val id = obj["pluginId"]!!.jsonPrimitive.content
                val patch = updates[id]
                if (patch == null) {
                    add(obj)
                } else {
                    add(
                        buildJsonObject {
                            for ((k, v) in obj) put(k, v)
                            put("activeRevision", JsonPrimitive(patch.first))
                            put("version", JsonPrimitive(patch.second))
                            put("contentSha256", JsonPrimitive(patch.third))
                        },
                    )
                }
            }
        }
        val updatedPackages = root["packages"]?.jsonArray?.let { pkgs ->
            buildJsonArray {
                for (elem in pkgs) {
                    val obj = elem.jsonObject
                    val id = obj["packageId"]!!.jsonPrimitive.content
                    val patch = updates[id]
                    if (patch == null) {
                        add(obj)
                    } else {
                        add(
                            buildJsonObject {
                                for ((k, v) in obj) put(k, v)
                                put("activeRevision", JsonPrimitive(patch.first))
                                put("version", JsonPrimitive(patch.second))
                                put("contentSha256", JsonPrimitive(patch.third))
                            },
                        )
                    }
                }
            }
        }
        val nextEntries = LinkedHashMap(root)
        nextEntries["plugins"] = updatedPlugins
        if (updatedPackages != null) nextEntries["packages"] = updatedPackages
        val nextRoot = JsonObject(nextEntries)
        fileStore.writePlainText("registry.json", json.encodeToString(JsonObject.serializer(), nextRoot))
    }

    private fun buildPrimaryJs(
        platform: String,
        version: String,
        tag: String,
    ): String = """
        module.exports = {
          platform: "$platform",
          version: "$version",
          supportedSearchType: ["music"],
          async search(query, page, type) {
            return {
              isEnd: true,
              data: [{ id: "1", title: "$tag:" + query, artist: "Tester", album: "Demo" }]
            };
          },
          async getMediaSource(item, quality) {
            return { url: "https://cdn.example.com/" + item.id + ".mp3" };
          }
        };
    """.trimIndent()

    private fun buildZipPackage(
        id: String,
        name: String,
        version: String,
        tag: String,
    ): ByteArray {
        val manifest = """
            {
              "manifestVersion": 1,
              "id": "$id",
              "name": "$name",
              "version": "$version",
              "kind": "primary",
              "main": "index.js"
            }
        """.trimIndent()
        val helperJs = """
            module.exports = {
              formatTitle(q) { return "$tag:" + q; }
            };
        """.trimIndent()
        val indexJs = """
            const helper = require("./lib/helper");
            module.exports = {
              platform: "$name",
              version: "$version",
              supportedSearchType: ["music"],
              async search(query, page, type) {
                return {
                  isEnd: true,
                  data: [{ id: "z1", title: helper.formatTitle(query), artist: "Pkg", album: "Pkg" }]
                };
              },
              async getMediaSource(item, quality) {
                return { url: "https://cdn.example.com/" + item.id + ".flac" };
              }
            };
        """.trimIndent()
        return PluginZipExtractor.packPackageFilesToZipBytes(
            manifestRawJson = manifest,
            modules = linkedMapOf(
                "plugin.json" to manifest,
                "index.js" to indexJs,
                "lib/helper.js" to helperJs,
            ),
            locales = emptyMap(),
            iconRelativePath = null,
            iconBytes = null,
        )
    }

    private fun buildLxEnhancerJs(version: String): String = """
        /*!
         * @name AtomicLxEnhancer
         * @description Test enhancer
         * @version $version
         * @author Tester
         */
        const { EVENT_NAMES, on, send } = globalThis.lx;
        on(EVENT_NAMES.request, ({ source, info }) => {
          return Promise.resolve("https://lx.example.com/" + source + "/" + info.type + ".flac");
        });
        send(EVENT_NAMES.inited, {
          openDevTools: false,
          sources: {
            kw: {
              name: "KW",
              type: "music",
              actions: ["musicUrl"],
              qualitys: ["128k", "flac"]
            }
          }
        });
    """.trimIndent()

    private class RecordingPluginJsEngine(
        private val delegate: PluginJsEngine,
    ) : PluginJsEngine by delegate {
        val cancelledPluginIds = CopyOnWriteArrayList<String>()

        override fun cancelPluginTasks(pluginId: String) {
            cancelledPluginIds.add(pluginId)
            delegate.cancelPluginTasks(pluginId)
        }
    }
}
