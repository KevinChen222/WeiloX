package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotEngine
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxBundleCache
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeTestBundleLoader
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MultiInstancePluginArchitectureTest {

    private lateinit var filesRootDir: File
    private lateinit var cacheRootDir: File
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var cookieRegistry: PluginCookieJarRegistry
    private lateinit var varsStore: PluginUserVariablesStore
    private lateinit var encryptedStorage: PluginEncryptedStorage
    private lateinit var snapshotStore: PluginSnapshotCacheStore
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var jsEngine: InProcessQuickJsEngine
    private lateinit var musicFreeAdapter: MusicFreePluginAdapter
    private lateinit var lxAdapter: LxEnhancerAdapter
    private lateinit var authCoordinator: PluginAuthCoordinator
    private val nowMs = AtomicLong(1_730_000_000_000L)
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        filesRootDir = Files.createTempDirectory("multi_inst_files").toFile()
        cacheRootDir = Files.createTempDirectory("multi_inst_cache").toFile()
        fileStore = PluginEncryptedFileStore(filesRootDir, AesGcmJvmPluginSecretCipher())
        cookieRegistry = PluginCookieJarRegistry(fileStore, clockMs = nowMs::get)
        varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        snapshotStore = PluginSnapshotCacheStore(
            rootDir = File(cacheRootDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
        )
        httpProxy = OkHttpPluginHttpProxy(cookieJarRegistry = cookieRegistry)
        jsEngine = InProcessQuickJsEngine(httpProxy = httpProxy)
        musicFreeAdapter = MusicFreePluginAdapter(
            jsEngine = jsEngine,
            encryptedStorage = encryptedStorage,
            hostVersionProvider = { "2.0.74" },
            languageProvider = { "en" },
            httpProxy = httpProxy,
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = jsEngine,
            encryptedStorage = encryptedStorage,
            languageProvider = { "en" },
        )
        authCoordinator = PluginAuthCoordinator(
            adapter = musicFreeAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
            clockMs = nowMs::get,
        )
    }

    @After
    fun tearDown() {
        jsEngine.close()
        filesRootDir.deleteRecursively()
        cacheRootDir.deleteRecursively()
    }

    private fun newManager(
        networkRegistrar: PluginInstanceNetworkRegistrar = NoOpPluginInstanceNetworkRegistrar,
        uninstallListeners: Set<PluginUninstallCleanupListener> = emptySet(),
    ): DefaultPluginManager = DefaultPluginManager(
        fileStore = fileStore,
        jsEngine = jsEngine,
        httpProxy = httpProxy,
        musicFreeAdapter = musicFreeAdapter,
        lxEnhancerAdapter = lxAdapter,
        authCoordinator = authCoordinator,
        snapshotCacheStore = snapshotStore,
        encryptedStorage = encryptedStorage,
        initialUninstallCleanupListeners = uninstallListeners,
        clockMs = nowMs::get,
        networkRegistrar = networkRegistrar,
    )

    @Test
    fun `at-sign segments preserve bijective paths without colliding with underscore package ids`() = runBlocking {
        assertEquals("navidrome@home", PluginEncryptedFileStore.sanitizeSegment("navidrome@home"))
        assertEquals("navidrome_home", PluginEncryptedFileStore.sanitizeSegment("navidrome_home"))
        assertEquals("navidrome@home", PluginSnapshotEngine.sanitizeSegment("navidrome@home"))
        assertEquals("navidrome_home", PluginSnapshotEngine.sanitizeSegment("navidrome_home"))

        for (invalid in listOf("", ".", "..", "@home", "home@", "a@@b", "a@b@c", "a..b@c")) {
            assertThrows(IllegalArgumentException::class.java) {
                PluginEncryptedFileStore.sanitizeSegment(invalid)
            }
            assertThrows(IllegalArgumentException::class.java) {
                PluginSnapshotEngine.sanitizeSegment(invalid)
            }
        }

        // Encrypted stores isolate "navidrome@home" vs "navidrome_home" on separate directories.
        varsStore.saveVariables("navidrome@home", mapOf("token" to "at_secret"))
        varsStore.saveVariables("navidrome_home", mapOf("token" to "underscore_secret"))
        assertEquals("at_secret", varsStore.getVariables("navidrome@home")["token"])
        assertEquals("underscore_secret", varsStore.getVariables("navidrome_home")["token"])
        assertTrue(File(filesRootDir, "secrets/navidrome@home/user_variables.enc").isFile)
        assertTrue(File(filesRootDir, "secrets/navidrome_home/user_variables.enc").isFile)

        encryptedStorage.set("navidrome@home", "k", JsonPrimitive("v_at"))
        encryptedStorage.set("navidrome_home", "k", JsonPrimitive("v_under"))
        encryptedStorage.flushAll()
        assertEquals("v_at", encryptedStorage.getString("navidrome@home", "k"))
        assertEquals("v_under", encryptedStorage.getString("navidrome_home", "k"))

        val url = "https://music.example.test/rest/ping".toHttpUrl()
        cookieRegistry.cookieJarFor("navidrome@home").saveFromResponse(
            url,
            listOf(Cookie.Builder().name("SID").value("c_at").domain("music.example.test").expiresAt(nowMs.get() + 60_000L).build()),
        )
        cookieRegistry.cookieJarFor("navidrome_home").saveFromResponse(
            url,
            listOf(Cookie.Builder().name("SID").value("c_under").domain("music.example.test").expiresAt(nowMs.get() + 60_000L).build()),
        )
        assertEquals("c_at", cookieRegistry.cookieJarFor("navidrome@home").snapshotCookieMap()["SID"])
        assertEquals("c_under", cookieRegistry.cookieJarFor("navidrome_home").snapshotCookieMap()["SID"])

        // Snapshot cache usage round-trips ServerId bijectively for both "@" and "_" directories!
        val atServerId = ServerId.forPluginInstance("navidrome", "home")
        val underServerId = ServerId.forPlugin("navidrome_home")
        snapshotStore.saveLikedSongs(
            "navidrome@home",
            "scope_a",
            PluginCatalogPage(
                items = persistentListOf(Song(id = "s1", serverId = atServerId, title = "At Song", displayArtist = "A", albumTitle = "B")),
                page = 1,
                isEnd = true,
            ),
        )
        snapshotStore.saveLikedSongs(
            "navidrome_home",
            "scope_a",
            PluginCatalogPage(
                items = persistentListOf(Song(id = "s2", serverId = underServerId, title = "Under Song", displayArtist = "A", albumTitle = "B")),
                page = 1,
                isEnd = true,
            ),
        )
        val usage = snapshotStore.getSnapshotCacheUsageByServer()
        assertTrue("Expected exact ServerId for navidrome@home, got ${usage.keys}", usage.containsKey(atServerId))
        assertTrue("Expected exact ServerId for navidrome_home, got ${usage.keys}", usage.containsKey(underServerId))
        assertEquals(2, usage.size)
        assertEquals(atServerId, snapshotStore.loadLikedSongs("navidrome@home", "scope_a")!!.value.items.single().serverId)
        assertEquals(underServerId, snapshotStore.loadLikedSongs("navidrome_home", "scope_a")!!.value.items.single().serverId)
    }

    @Test
    fun `registry v5 upgrades seamlessly to v6 without loading JS bundles into RAM`() = runBlocking {
        val legacyCode = """
            module.exports = {
              platform: "Legacy Single",
              version: "1.0.0",
              supportedSearchType: ["music"],
              async search(query, page, type) {
                return { isEnd: true, data: [{ id: "1", title: "legacy:" + query, artist: "A", album: "B" }] };
              }
            };
        """.trimIndent()
        fileStore.writePlainText("scripts/legacy_single.js", legacyCode)
        val v5Registry = """
            {
              "version": 5,
              "plugins": [
                {
                  "pluginId": "legacy_single",
                  "name": "Legacy Single",
                  "version": "1.0.0",
                  "kind": "PRIMARY",
                  "enabled": true,
                  "packageFormat": "SINGLE_JS",
                  "supportedSearchTypes": ["SONG"]
                }
              ]
            }
        """.trimIndent()
        fileStore.writePlainText("registry.json", v5Registry)

        val booted = newManager()
        assertEquals(0, booted.cachedCodeBundleCountForTest)
        assertEquals(1, booted.installedPlugins.value.size)
        assertEquals(1, booted.installedPackages.value.size)

        val plugin = booted.installedPlugins.value.single()
        assertEquals("legacy_single", plugin.pluginId)
        assertEquals("legacy_single", plugin.packageId)
        assertNull(plugin.instanceId)
        assertFalse(plugin.isMultiInstance)
        assertEquals(ServerId("plugin:legacy_single"), plugin.serverId)

        val pkg = booted.installedPackages.value.single()
        assertEquals("legacy_single", pkg.packageId)
        assertEquals(listOf("legacy_single"), pkg.instanceScopeKeys)

        val persistedRoot = json.parseToJsonElement(fileStore.readPlainText("registry.json")!!).jsonObject
        assertEquals(6, persistedRoot["version"]!!.jsonPrimitive.int)
        assertEquals(1, persistedRoot["packages"]!!.jsonArray.size)
        assertEquals(1, persistedRoot["plugins"]!!.jsonArray.size)

        // Existing single-instance source executes and uninstalls identically to v5.
        val songs = booted.search(plugin.serverId, "jazz", PluginSearchType.SONG, 1).getOrThrow().songs
        assertEquals("legacy:jazz", songs.single().title)
        booted.uninstallPlugin("legacy_single").getOrThrow()
        assertTrue(booted.installedPlugins.value.isEmpty())
        assertTrue(booted.installedPackages.value.isEmpty())
        assertFalse(File(filesRootDir, "scripts/legacy_single.js").exists())
    }

    @Test
    fun `multi-instance lifecycle isolates state shares package and bytecode cache and upgrades atomically`() =
        runBlocking {
            val registeredEvents = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
            val removedEvents = CopyOnWriteArrayList<Pair<String, ServerId>>()
            val uninstallEvents = CopyOnWriteArrayList<Pair<String, ServerId>>()
            val registrar = object : PluginInstanceNetworkRegistrar {
                override fun onInstanceRegisteredOrUpdated(plugin: InstalledPlugin, userVariables: Map<String, String>) {
                    registeredEvents.add(plugin.pluginId to userVariables)
                }

                override fun onInstanceRemoved(pluginScopeKey: String, serverId: ServerId) {
                    removedEvents.add(pluginScopeKey to serverId)
                }
            }
            val cleanupListener = PluginUninstallCleanupListener { pluginId, serverId ->
                uninstallEvents.add(pluginId to serverId)
            }

            val manager = newManager(
                networkRegistrar = registrar,
                uninstallListeners = setOf(cleanupListener),
            )

            // 1. Install multi-instance ZIP package with autoCreateInstance = false -> 1 package, 0 instances.
            val v1Zip = buildMultiInstanceNavidromeZip(version = "1.0.0", tag = "v1")
            val installedPkg = manager.installFromZipBytes(v1Zip, autoCreateInstance = false).getOrThrow()
            assertEquals("weilox.navidrome", installedPkg.packageId)
            assertTrue(installedPkg.supportsMultiInstance)
            assertTrue(installedPkg.instanceScopeKeys.isEmpty())
            assertTrue(manager.installedPlugins.value.isEmpty())
            assertEquals(1, manager.installedPackages.value.size)

            // 2. Create two isolated instances (explicit ID + generated deterministic inst_<8hex>).
            val home = manager.createInstance(
                packageId = "weilox.navidrome",
                instanceName = "Home NAS",
                instanceId = "home",
                initialUserVariables = mapOf("serverLabel" to "HOME-SRV", "apiKey" to "home_secret_1"),
            ).getOrThrow()
            val office = manager.createInstance(
                packageId = "weilox.navidrome",
                instanceName = "Office NAS",
                instanceId = null,
                initialUserVariables = mapOf("serverLabel" to "OFFICE-SRV", "apiKey" to "office_secret_2"),
            ).getOrThrow()

            assertEquals("weilox.navidrome@home", home.pluginId)
            assertEquals(ServerId("plugin:weilox.navidrome@home"), home.serverId)
            assertEquals("weilox.navidrome", home.packageId)
            assertEquals("home", home.instanceId)
            assertEquals("Home NAS", home.name)
            assertTrue(home.isMultiInstance)

            assertEquals("weilox.navidrome", office.packageId)
            assertNotNull(office.instanceId)
            assertTrue("Expected inst_<8hex>, got ${office.instanceId}", office.instanceId!!.matches(Regex("^inst_[0-9a-f]{8}$")))
            assertEquals("Office NAS", office.name)
            assertNotEquals(home.pluginId, office.pluginId)
            assertEquals(2, manager.installedPlugins.value.size)
            assertEquals(listOf(home.pluginId, office.pluginId), manager.installedPackages.value.single().instanceScopeKeys)

            // Verify network registrar received initial user variables for both instances.
            assertTrue(registeredEvents.any { it.first == home.pluginId && it.second["serverLabel"] == "HOME-SRV" })
            assertTrue(registeredEvents.any { it.first == office.pluginId && it.second["serverLabel"] == "OFFICE-SRV" })

            // 3. Strict execution & storage isolation while sharing ONE code bundle on disk & in RAM!
            val sandboxCacheBeforeSearch = jsEngine.bundleCacheSize()
            val homeSongs = manager.search(home.serverId, "rock", PluginSearchType.SONG, 1).getOrThrow().songs
            val officeSongs = manager.search(office.serverId, "rock", PluginSearchType.SONG, 1).getOrThrow().songs
            assertEquals("v1:HOME-SRV:rock", homeSongs.single().title)
            assertEquals("v1:OFFICE-SRV:rock", officeSongs.single().title)
            assertEquals(home.serverId, homeSongs.single().serverId)
            assertEquals(office.serverId, officeSongs.single().serverId)
            assertEquals(1, manager.cachedCodeBundleCountForTest)
            assertEquals(sandboxCacheBeforeSearch + 1, jsEngine.bundleCacheSize())

            // Verify env.storage, cookies, and snapshots remain strictly isolated per instance.
            assertEquals("HOME-SRV", encryptedStorage.getString(home.pluginId, "lastLabel"))
            assertEquals("OFFICE-SRV", encryptedStorage.getString(office.pluginId, "lastLabel"))
            val apiUrl = "https://nas.example.test/rest/ping".toHttpUrl()
            cookieRegistry.cookieJarFor(home.pluginId).saveFromResponse(
                apiUrl,
                listOf(Cookie.Builder().name("JSESSIONID").value("home_cookie").domain("nas.example.test").expiresAt(nowMs.get() + 60_000L).build()),
            )
            cookieRegistry.cookieJarFor(office.pluginId).saveFromResponse(
                apiUrl,
                listOf(Cookie.Builder().name("JSESSIONID").value("office_cookie").domain("nas.example.test").expiresAt(nowMs.get() + 60_000L).build()),
            )
            assertEquals("home_cookie", cookieRegistry.cookieJarFor(home.pluginId).snapshotCookieMap()["JSESSIONID"])
            assertEquals("office_cookie", cookieRegistry.cookieJarFor(office.pluginId).snapshotCookieMap()["JSESSIONID"])

            manager.saveUserLikedSongsSnapshot(
                home.serverId,
                PluginCatalogPage(items = persistentListOf(homeSongs.single()), page = 1, isEnd = true),
            )
            manager.saveUserLikedSongsSnapshot(
                office.serverId,
                PluginCatalogPage(items = persistentListOf(officeSongs.single()), page = 1, isEnd = true),
            )
            assertEquals("v1:HOME-SRV:rock", manager.loadUserLikedSongsSnapshot(home.serverId)!!.data.items.single().title)
            assertEquals("v1:OFFICE-SRV:rock", manager.loadUserLikedSongsSnapshot(office.serverId)!!.data.items.single().title)

            // PluginRuntimeTestBundleLoader loads shared package via plugin.packageId!
            val loadedHomeBundle = PluginRuntimeTestBundleLoader.load(fileStore, json, home)
            val loadedOfficeBundle = PluginRuntimeTestBundleLoader.load(fileStore, json, office)
            assertNotNull(loadedHomeBundle)
            assertNotNull(loadedOfficeBundle)
            assertEquals(loadedHomeBundle!!.bundle.codeSha256, loadedOfficeBundle!!.bundle.codeSha256)

            // 4. Rename instance and verify persistence across cold boot.
            val renamedHome = manager.renameInstance(home.pluginId, "Home FLAC Server").getOrThrow()
            assertEquals("Home FLAC Server", renamedHome.name)

            val coldBooted = newManager(networkRegistrar = registrar)
            assertEquals(0, coldBooted.cachedCodeBundleCountForTest)
            assertEquals(2, coldBooted.installedPlugins.value.size)
            assertEquals("Home FLAC Server", coldBooted.installedPlugins.value.first { it.pluginId == home.pluginId }.name)
            assertEquals("Office NAS", coldBooted.installedPlugins.value.first { it.pluginId == office.pluginId }.name)

            // 5. Atomic package upgrade v1 -> v2 updates BOTH instances while preserving names, enabled, & secrets!
            coldBooted.setPluginEnabled(office.pluginId, enabled = false).getOrThrow()
            val v2Zip = buildMultiInstanceNavidromeZip(version = "2.0.0", tag = "v2")
            val upgradedPkg = coldBooted.installFromZipBytes(v2Zip, autoCreateInstance = false).getOrThrow()
            assertEquals("2.0.0", upgradedPkg.version)
            val homeV2 = coldBooted.installedPlugins.value.first { it.pluginId == home.pluginId }
            val officeV2 = coldBooted.installedPlugins.value.first { it.pluginId == office.pluginId }
            assertEquals("2.0.0", homeV2.version)
            assertEquals("2.0.0", officeV2.version)
            assertEquals("Home FLAC Server", homeV2.name)
            assertEquals("Office NAS", officeV2.name)
            assertTrue(homeV2.enabled)
            assertFalse(officeV2.enabled)
            assertEquals("home_secret_1", coldBooted.getUserVariables(home.pluginId)["apiKey"])
            assertEquals("office_secret_2", coldBooted.getUserVariables(office.pluginId)["apiKey"])
            assertEquals("v2:HOME-SRV:pop", coldBooted.search(home.serverId, "pop", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)

            // 6. Backup export deduplicates localPackageBase64 across sibling instances and restores both cleanly!
            val backupEntries = coldBooted.exportBackupManifest(includeLocalScripts = true)
            assertEquals(2, backupEntries.size)
            assertEquals(1, backupEntries.count { !it.localPackageBase64.isNullOrBlank() })
            assertTrue(backupEntries.all { it.packageId == "weilox.navidrome" && it.supportsMultiInstance })

            // 7. Deleting ONE instance clears only its isolated state while keeping shared package & sibling alive!
            coldBooted.setPluginEnabled(office.pluginId, enabled = true).getOrThrow()
            coldBooted.deleteInstance(home.pluginId).getOrThrow()
            assertEquals(1, coldBooted.installedPlugins.value.size)
            assertEquals(office.pluginId, coldBooted.installedPlugins.value.single().pluginId)
            assertEquals(1, coldBooted.installedPackages.value.size)
            assertTrue(coldBooted.getUserVariables(home.pluginId).isEmpty())
            assertNull(encryptedStorage.getString(home.pluginId, "lastLabel"))
            assertTrue(cookieRegistry.cookieJarFor(home.pluginId).snapshotCookieMap().isEmpty())
            assertNull(coldBooted.loadUserLikedSongsSnapshot(home.serverId))
            assertTrue(removedEvents.any { it.first == home.pluginId && it.second == home.serverId })

            // Sibling instance still has all its secrets and runs against the shared package!
            assertEquals("office_secret_2", coldBooted.getUserVariables(office.pluginId)["apiKey"])
            assertEquals("office_cookie", cookieRegistry.cookieJarFor(office.pluginId).snapshotCookieMap()["JSESSIONID"])
            assertEquals("v2:OFFICE-SRV:jazz", coldBooted.search(office.serverId, "jazz", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)

            // 8. Uninstalling the package removes ALL remaining instances + shared package files!
            coldBooted.uninstallPackage("weilox.navidrome").getOrThrow()
            assertTrue(coldBooted.installedPlugins.value.isEmpty())
            assertTrue(coldBooted.installedPackages.value.isEmpty())
            assertFalse(File(filesRootDir, "packages/weilox.navidrome").exists())
            assertTrue(removedEvents.any { it.first == office.pluginId && it.second == office.serverId })

            // 9. Restore deduplicated multi-instance backup onto clean state!
            val restoredCount = coldBooted.restoreBackupManifest(backupEntries).getOrThrow()
            assertEquals(2, restoredCount)
            assertEquals(1, coldBooted.installedPackages.value.size)
            assertEquals(2, coldBooted.installedPlugins.value.size)
            assertEquals("Home FLAC Server", coldBooted.installedPlugins.value.first { it.pluginId == home.pluginId }.name)
            assertEquals("Office NAS", coldBooted.installedPlugins.value.first { it.pluginId == office.pluginId }.name)
            assertFalse(coldBooted.installedPlugins.value.first { it.pluginId == office.pluginId }.enabled)
            assertTrue(uninstallEvents.isEmpty()) // listener registered on initial manager only
        }

    @Test
    fun `SandboxBundleCache shares one cached entry across sibling instances with same packageId`() {
        val cache = SandboxBundleCache(maxEntries = 4)
        val sha = "deadbeef1234"
        val storeReq = PluginJsEvalRequest(
            pluginId = "weilox.navidrome@home",
            mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
            scriptCode = "module.exports = { platform: 'Navidrome' };",
            codeSha256 = sha,
            omitCodePayload = false,
        )
        assertNotNull(cache.hydrateOrStore(storeReq))
        assertEquals(1, cache.size())
        assertTrue(cache.contains("weilox.navidrome", sha))
        assertTrue(cache.contains("weilox.navidrome@office", sha))

        val siblingReq = PluginJsEvalRequest(
            pluginId = "weilox.navidrome@office",
            mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
            scriptCode = "",
            codeSha256 = sha,
            omitCodePayload = true,
        )
        val hydrated = cache.hydrateOrStore(siblingReq)
        assertNotNull(hydrated)
        assertEquals("weilox.navidrome@office", hydrated!!.pluginId)
        assertEquals("module.exports = { platform: 'Navidrome' };", hydrated.scriptCode)
        assertEquals(1, cache.size())
        assertEquals(1L, cache.hitCount())
    }

    @Test
    fun `confirmInstallPlugin defaults to package-only for multi-instance and prunes ghost placeholders`() = runBlocking {
        val uninstalled = CopyOnWriteArrayList<Pair<String, ServerId>>()
        val manager = newManager(
            uninstallListeners = setOf(PluginUninstallCleanupListener { id, sid -> uninstalled.add(id to sid) }),
        )
        val zipBytes = buildMultiInstanceNavidromeZip(version = "1.0.0", tag = "v1")
        val preview = manager.previewPluginFromBytes(zipBytes, "weilox-navidrome-v1.0.0.wlxplugin").getOrThrow()
        assertTrue(preview.supportsMultiInstance)

        // 1. Default confirmInstallPlugin (autoCreateInstance = null) installs package ONLY with 0 blank instances.
        val imported = manager.confirmInstallPlugin(preview).getOrThrow()
        assertFalse(imported.createdInstance)
        assertNotNull(imported.installedPackage)
        assertEquals("weilox.navidrome", imported.installedPackage!!.packageId)
        assertTrue(imported.installedPackage!!.instanceScopeKeys.isEmpty())
        assertTrue(manager.installedPlugins.value.isEmpty())
        assertEquals(1, manager.installedPackages.value.size)

        // 2. Explicit autoCreateInstance = true creates a single blank inst_* placeholder.
        val withPlaceholder = manager.confirmInstallPlugin(preview, autoCreateInstance = true).getOrThrow()
        assertTrue(withPlaceholder.createdInstance)
        assertEquals(1, manager.installedPlugins.value.size)
        val ghost = manager.installedPlugins.value.single()
        assertTrue(ghost.instanceId!!.startsWith("inst_"))
        assertEquals("Navidrome", ghost.name)

        // 3. Pruning with NO sibling configured instances keeps the lone placeholder intact.
        assertEquals(0, manager.pruneUnconfiguredGhostInstances("weilox.navidrome"))
        assertEquals(1, manager.installedPlugins.value.size)

        // 4. Creating a named configured sibling automatically prunes the blank inst_* ghost placeholder.
        val configured = manager.createInstance(
            packageId = "weilox.navidrome",
            instanceName = "home",
            instanceId = "mig_home",
            initialUserVariables = mapOf("serverLabel" to "HOME"),
        ).getOrThrow()
        assertEquals(listOf(configured.pluginId), manager.installedPlugins.value.map { it.pluginId })
        assertTrue(uninstalled.any { it.first == ghost.pluginId && it.second == ghost.serverId })

        // 5. Boot reconciliation also prunes pre-existing blank inst_* ghosts persisted alongside configured siblings.
        val rawRegistry = fileStore.readPlainText(PluginRegistryStore.REGISTRY_RELATIVE_PATH)!!
        val rootObj = json.parseToJsonElement(rawRegistry).jsonObject
        val existingPluginJson = rootObj["plugins"]!!.jsonArray.single().toString()
        val ghostPluginJson = existingPluginJson
            .replace("\"weilox.navidrome@mig_home\"", "\"weilox.navidrome@inst_c58d007b\"")
            .replace("\"mig_home\"", "\"inst_c58d007b\"")
            .replace("\"name\":\"home\"", "\"name\":\"Navidrome\"")
            .replace("\"instanceName\":\"home\"", "\"instanceName\":\"Navidrome\"")
        val injectedRegistry = rawRegistry.replace(
            "\"plugins\":[$existingPluginJson]",
            "\"plugins\":[$ghostPluginJson,$existingPluginJson]",
        )
        fileStore.writePlainText(PluginRegistryStore.REGISTRY_RELATIVE_PATH, injectedRegistry)

        val rebooted = newManager()
        assertEquals(listOf("weilox.navidrome@mig_home"), rebooted.installedPlugins.value.map { it.pluginId })
        assertEquals(listOf("weilox.navidrome@mig_home"), rebooted.installedPackages.value.single().instanceScopeKeys)
    }

    private fun buildMultiInstanceNavidromeZip(version: String, tag: String): ByteArray {
        val manifest = """
            {
              "schemaVersion": 1,
              "id": "weilox.navidrome",
              "name": "Navidrome",
              "version": "$version",
              "author": "WeiloX",
              "kind": "primary",
              "supportsMultiInstance": true,
              "main": "src/index.js",
              "supportedSearchType": ["music"],
              "userVariables": [
                { "key": "serverLabel", "name": "Server Label", "type": "text" },
                { "key": "apiKey", "name": "API Key", "type": "password", "secret": true }
              ]
            }
        """.trimIndent()
        val entryJs = """
            module.exports = {
              platform: "Navidrome",
              version: "$version",
              supportedSearchType: ["music"],
              async search(query, page, type) {
                const vars = env.getUserVariables() || {};
                const label = vars.serverLabel || "UNSET";
                env.storage.set("lastLabel", label);
                return {
                  isEnd: true,
                  data: [{ id: "trk_" + label, title: "$tag:" + label + ":" + query, artist: "Artist", album: "Album" }]
                };
              }
            };
        """.trimIndent()
        return PluginZipExtractor.packPackageFilesToZipBytes(
            manifestRawJson = manifest,
            modules = mapOf("src/index.js" to entryJs),
            locales = emptyMap(),
        )
    }
}
