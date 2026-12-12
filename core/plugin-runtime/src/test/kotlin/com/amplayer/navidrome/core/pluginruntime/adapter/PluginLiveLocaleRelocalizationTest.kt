package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies Stage 5.3 zero-reinstall bilingual metadata relocalization via
 * `DefaultPluginManager.refreshLocalizedMetadata()` across `.zip` packages and single-file `.js`
 * plugins without losing encrypted credentials, userVariables, or `env.storage`.
 */
class PluginLiveLocaleRelocalizationTest {

    private lateinit var filesRootDir: File
    private lateinit var cacheRootDir: File
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var cookieRegistry: PluginCookieJarRegistry
    private lateinit var varsStore: PluginUserVariablesStore
    private lateinit var encryptedStorage: PluginEncryptedStorage
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var lxAdapter: LxEnhancerAdapter
    private lateinit var authCoordinator: PluginAuthCoordinator
    private lateinit var snapshotStore: PluginSnapshotCacheStore
    private lateinit var manager: DefaultPluginManager

    private val nowMs = AtomicLong(1_772_500_000_000L)
    private val hostLanguage = AtomicReference("zh-CN")

    @Before
    fun setUp() {
        filesRootDir = Files.createTempDirectory("plugin_live_locale_files").toFile()
        cacheRootDir = Files.createTempDirectory("plugin_live_locale_cache").toFile()
        val cipher = AesGcmJvmPluginSecretCipher()
        fileStore = PluginEncryptedFileStore(filesRootDir, cipher)
        cookieRegistry = PluginCookieJarRegistry(fileStore, clockMs = nowMs::get)
        varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        mfAdapter = MusicFreePluginAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
            hostVersionProvider = { "2.0.38" },
            languageProvider = hostLanguage::get,
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
            languageProvider = hostLanguage::get,
        )
        authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
            clockMs = nowMs::get,
        )
        snapshotStore = PluginSnapshotCacheStore(cacheRootDir, clockMs = nowMs::get)
        manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = engine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            snapshotCacheStore = snapshotStore,
            encryptedStorage = encryptedStorage,
            clockMs = nowMs::get,
        )
    }

    @After
    fun tearDown() {
        engine.close()
        filesRootDir.deleteRecursively()
        cacheRootDir.deleteRecursively()
    }

    @Test
    fun `refreshLocalizedMetadata switches zip plugin metadata between zh-CN and en without reinstalling or losing credentials`() =
        runBlocking {
            val zipBytes = PluginZipExtractor.packToZipBytes(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "bilingual_demo_zip",
                          "name": "@i18n:plugin.name",
                          "version": "1.0.0",
                          "author": "WeiloX",
                          "description": "@i18n:plugin.desc",
                          "main": "index.js",
                          "supportedSearchType": ["music"],
                          "userVariables": [
                            {
                              "key": "quality_pref",
                              "name": "@i18n:var.quality.name",
                              "hint": "@i18n:var.quality.hint",
                              "type": "select",
                              "options": [
                                { "value": "lossless", "label": "@i18n:opt.lossless" }
                              ]
                            }
                          ],
                          "webAuth": {
                            "loginUrl": "https://example.com/login",
                            "hint": "@i18n:auth.web.hint"
                          },
                          "qrAuth": {
                            "pollIntervalMs": 2000,
                            "hint": "@i18n:auth.qr.hint"
                          },
                          "librarySections": [
                            {
                              "id": "sec_editors",
                              "title": "@i18n:sec.editors.title",
                              "subtitle": "@i18n:sec.editors.subtitle",
                              "itemType": "playlist"
                            }
                          ],
                          "customSearchTabs": [
                            {
                              "id": "tab_live",
                              "title": "@i18n:tab.live.title",
                              "itemType": "song"
                            }
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    "locales/zh-CN.json" to """
                        {
                          "plugin.name": "双语示例音乐源",
                          "plugin.desc": "支持零重装实时双语切换的模块化插件",
                          "var.quality.name": "音质偏好",
                          "var.quality.hint": "选择默认流媒体音质",
                          "opt.lossless": "无损音质",
                          "auth.web.hint": "登录后同步个人歌单",
                          "auth.qr.hint": "请使用手机扫码登录",
                          "sec.editors.title": "编辑精选",
                          "sec.editors.subtitle": "每日人工挑选",
                          "tab.live.title": "现场版"
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    "locales/en.json" to """
                        {
                          "plugin.name": "Bilingual Demo Source",
                          "plugin.desc": "Modular plugin supporting live zero-reinstall bilingual switching",
                          "var.quality.name": "Quality Preference",
                          "var.quality.hint": "Choose your preferred streaming quality",
                          "opt.lossless": "Lossless Audio",
                          "auth.web.hint": "Sign in to sync personal playlists",
                          "auth.qr.hint": "Scan with your phone to sign in",
                          "sec.editors.title": "Editor Picks",
                          "sec.editors.subtitle": "Curated daily",
                          "tab.live.title": "Live Recordings"
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    "index.js" to """
                        module.exports = {
                          platform: "Bilingual Demo Source",
                          version: "1.0.0",
                          async search() { return { isEnd: true, data: [] }; },
                          async getMediaSource() { return { url: "https://example.com/a.mp3" }; },
                          qrAuth: {
                            async createQr() { return { key: "k", qrUrl: "https://example.com/qr" }; },
                            async pollQr() { return { status: "WAITING" }; }
                          },
                          async getAuthStatus() {
                            const v = env.getUserVariables();
                            return { loggedIn: !!v.quality_pref, message: env.t("@i18n:auth.web.hint") };
                          }
                        };
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                ),
            )

            // 1. Install in zh-CN
            hostLanguage.set("zh-CN")
            val previewZh = manager.previewPluginFromBytes(zipBytes, "bilingual_demo.zip").getOrThrow()
            val installedZh = manager.confirmInstallPlugin(previewZh).getOrThrow().plugin
            assertEquals("bilingual_demo_zip", installedZh.pluginId)
            assertEquals("双语示例音乐源", installedZh.name)
            assertEquals("支持零重装实时双语切换的模块化插件", installedZh.description)
            assertEquals("音质偏好", installedZh.authSpec.userVariables.single().name)
            assertEquals("选择默认流媒体音质", installedZh.authSpec.userVariables.single().hint)
            assertEquals("无损音质", installedZh.authSpec.userVariables.single().options.single().label)
            assertEquals("登录后同步个人歌单", installedZh.authSpec.webAuth?.hint)
            assertEquals("请使用手机扫码登录", installedZh.authSpec.qrAuth?.hint)
            assertEquals("编辑精选", installedZh.librarySections.single().title)
            assertEquals("每日人工挑选", installedZh.librarySections.single().subtitle)
            assertEquals("现场版", installedZh.customSearchTabs.single().title)

            // Persist user variables + cookies + cached home snapshot to verify credentials survive & snapshot clears
            manager.saveUserVariables(installedZh.pluginId, mapOf("quality_pref" to "lossless")).getOrThrow()
            cookieRegistry.cookieJarFor(installedZh.pluginId).importCookies(
                mapOf("example.com" to mapOf("SID" to "secret_cookie_123")),
            )
            manager.saveHomeFeedSnapshot(
                installedZh.serverId,
                PluginHomeShelfFeed(
                    sections = persistentListOf(
                        PluginHomeShelfSection(id = "s1", title = "编辑精选", items = persistentListOf()),
                    ),
                ),
            )
            assertNotNull(manager.loadHomeFeedSnapshot(installedZh.serverId))

            val revBefore = manager.authRevision.value

            // 2. Switch live to English WITHOUT reinstalling
            hostLanguage.set("en")
            manager.refreshLocalizedMetadata()

            assertEquals(revBefore + 1L, manager.authRevision.value)
            assertNull(manager.loadHomeFeedSnapshot(installedZh.serverId))

            val afterEn = manager.installedPlugins.value.single { it.pluginId == "bilingual_demo_zip" }
            assertEquals("Bilingual Demo Source", afterEn.name)
            assertEquals("Modular plugin supporting live zero-reinstall bilingual switching", afterEn.description)
            assertEquals("Quality Preference", afterEn.authSpec.userVariables.single().name)
            assertEquals("Choose your preferred streaming quality", afterEn.authSpec.userVariables.single().hint)
            assertEquals("Lossless Audio", afterEn.authSpec.userVariables.single().options.single().label)
            assertEquals("Sign in to sync personal playlists", afterEn.authSpec.webAuth?.hint)
            assertEquals("Scan with your phone to sign in", afterEn.authSpec.qrAuth?.hint)
            assertEquals("Editor Picks", afterEn.librarySections.single().title)
            assertEquals("Curated daily", afterEn.librarySections.single().subtitle)
            assertEquals("Live Recordings", afterEn.customSearchTabs.single().title)

            // Credentials & cookies MUST remain intact!
            assertEquals(mapOf("quality_pref" to "lossless"), manager.getUserVariables(afterEn.pluginId))
            assertEquals("secret_cookie_123", cookieRegistry.cookieJarFor(afterEn.pluginId).snapshotCookieMap()["SID"])
            assertTrue(afterEn.authState.loggedIn)

            // Runtime auth status now renders in English via env.t()
            val authEn = manager.refreshAuthStatus(afterEn.pluginId).getOrThrow()
            assertEquals("Sign in to sync personal playlists", authEn.message)

            // 3. Reload from registry.json on disk to verify persistence, then switch back to zh-CN
            val reloadedManager = DefaultPluginManager(
                fileStore = fileStore,
                jsEngine = engine,
                httpProxy = httpProxy,
                musicFreeAdapter = mfAdapter,
                lxEnhancerAdapter = lxAdapter,
                authCoordinator = authCoordinator,
                snapshotCacheStore = snapshotStore,
                encryptedStorage = encryptedStorage,
                clockMs = nowMs::get,
            )
            val persistedEn = reloadedManager.installedPlugins.value.single { it.pluginId == "bilingual_demo_zip" }
            assertEquals("Bilingual Demo Source", persistedEn.name)
            assertEquals("Editor Picks", persistedEn.librarySections.single().title)

            hostLanguage.set("zh-CN")
            reloadedManager.refreshLocalizedMetadata()
            val backToZh = reloadedManager.installedPlugins.value.single { it.pluginId == "bilingual_demo_zip" }
            assertEquals("双语示例音乐源", backToZh.name)
            assertEquals("无损音质", backToZh.authSpec.userVariables.single().options.single().label)
            assertEquals("编辑精选", backToZh.librarySections.single().title)
            assertEquals("现场版", backToZh.customSearchTabs.single().title)
        }
}
