package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.lang.reflect.Proxy
import java.util.Base64
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginPackageUiV35Test {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun safMimeTypesAllowBothZipPackagesAndJsScripts() {
        val mimes = PLUGIN_SCRIPT_MIME_TYPES.toSet()
        assertTrue("application/zip" in mimes)
        assertTrue("application/x-zip-compressed" in mimes)
        assertTrue("application/octet-stream" in mimes)
        assertTrue("application/javascript" in mimes)
        assertTrue("text/javascript" in mimes)
        assertTrue("text/plain" in mimes)
        assertTrue("*/*" in mimes)
    }

    @Test
    fun previewLocalScriptUriRoutesRawZipBytesAndDisplayNameToPreviewPluginFromBytes() = runTest(testDispatcher) {
        // Raw ZIP bytes containing non-UTF8 bytes (0x80..0xFF) must NOT be mangled via UTF-8 decoding
        val rawZipBytes = byteArrayOf(
            0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00,
            0x08, 0x00, 0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0x99.toByte(),
        )
        val expectedPreview = PluginPreviewInfo(
            pluginId = "example-modular",
            name = "Example Modular",
            version = "3.0.0",
            sourceCode = "module.exports = {};",
            sha256Digest = "sha256-zip",
            packageFormat = PluginPackageFormat.ZIP_PACKAGE,
            iconBase64 = Base64.getEncoder().encodeToString(minimalPngBytes()),
            packageFileCount = 11,
            packageBytesBase64 = Base64.getEncoder().encodeToString(rawZipBytes),
        )
        val fakeManager = CapturingBytesPluginManager(
            onPreviewBytes = { _, _, _ -> Result.success(expectedPreview) },
        )
        val vm = createViewModel(fakeManager = fakeManager)

        vm.previewLocalPluginBytes(
            readBytes = { Result.success(rawZipBytes) },
            resolveDisplayName = { "example-modular.wlxplugin" },
        )
        advanceUntilIdle()

        assertEquals(1, fakeManager.previewBytesCalls)
        assertEquals(0, fakeManager.previewSourceCalls)
        assertArrayEquals(rawZipBytes, fakeManager.lastBytes)
        assertEquals("example-modular.wlxplugin", fakeManager.lastFileName)
        assertNull(fakeManager.lastSrcUrl)
        assertEquals(expectedPreview, vm.importState.value.pendingPreview)
        assertFalse(vm.importState.value.isLoading)
        assertNull(vm.importState.value.errorMessage)
    }

    @Test
    fun previewLocalScriptUriHandlesOversizedAndEmptyDocumentsGracefully() = runTest(testDispatcher) {
        val fakeManager = CapturingBytesPluginManager()
        val strings = mapOf(
            R.string.plugin_import_file_too_large to "TOO_LARGE",
            R.string.plugin_import_file_read_error to "READ_ERROR",
        )

        val oversizedVm = createViewModel(
            fakeManager = fakeManager,
            getString = { id, _ -> strings[id] ?: "res#$id" },
        )
        oversizedVm.previewLocalPluginBytes(
            readBytes = { Result.failure(PluginSourceViewModel.PluginImportTooLargeException()) },
        )
        advanceUntilIdle()
        assertEquals("TOO_LARGE", oversizedVm.importState.value.errorMessage)
        assertEquals(0, fakeManager.previewBytesCalls)

        val emptyVm = createViewModel(
            fakeManager = fakeManager,
            getString = { id, _ -> strings[id] ?: "res#$id" },
        )
        emptyVm.previewLocalPluginBytes(
            readBytes = { Result.success(ByteArray(0)) },
        )
        advanceUntilIdle()
        assertEquals("READ_ERROR", emptyVm.importState.value.errorMessage)
        assertEquals(0, fakeManager.previewBytesCalls)
        assertEquals(4_718_592, PluginSourceViewModel.MAX_PLUGIN_IMPORT_BYTES)
    }

    @Test
    fun formatPluginPackageFormatSummaryDistinguishesZipPackagesAndSingleJsScripts() {
        assertEquals(
            "Modular Package · 12 file(s)",
            formatPluginPackageFormatSummary(
                packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                packageFileCount = 12,
            ),
        )
        assertEquals(
            "Modular Package · 1 file(s)",
            formatPluginPackageFormatSummary(
                packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                packageFileCount = 0,
            ),
        )
        assertEquals(
            "Single-File Script",
            formatPluginPackageFormatSummary(
                packageFormat = PluginPackageFormat.SINGLE_JS,
                packageFileCount = 1,
            ),
        )
    }

    @Test
    fun deepLinkParserAcceptsHttpsZipAndWlxpluginUrls() {
        val encodedZip = "weilox://install-plugin?url=https%3A%2F%2Fplugins.example.com%2Freleases%2Fdemo.zip"
        assertTrue(PluginDeepLinkParser.isPluginInstallDeepLink(encodedZip))
        assertEquals(
            "https://plugins.example.com/releases/demo.zip",
            PluginDeepLinkParser.extractPluginScriptUrl(encodedZip),
        )

        val plainWlx = "weilox://install-plugin?url=https://plugins.example.com/demo.wlxplugin"
        assertTrue(PluginDeepLinkParser.isPluginInstallDeepLink(plainWlx))
        assertEquals(
            "https://plugins.example.com/demo.wlxplugin",
            PluginDeepLinkParser.extractPluginScriptUrl(plainWlx),
        )

        // Plain HTTP remains rejected even for .zip
        assertNull(
            PluginDeepLinkParser.extractPluginScriptUrl("weilox://install-plugin?url=http://plugins.example.com/demo.zip"),
        )
    }

    @Test
    fun pluginIconSourceResolutionAndBase64ValidationEnforceFallbackAndSafeMagic() {
        // Precedence: permission warning > filePath > base64 > fallback
        assertEquals(
            PluginIconSource.Fallback,
            resolvePluginIconSource(
                iconFilePath = "/data/user/0/app/files/icon.png",
                iconBase64 = "abc",
                hasPermissionWarning = true,
            ),
        )
        assertEquals(
            PluginIconSource.FilePath("/data/user/0/app/files/icon.png"),
            resolvePluginIconSource(
                iconFilePath = " /data/user/0/app/files/icon.png ",
                iconBase64 = "abc",
                hasPermissionWarning = false,
            ),
        )
        assertEquals(
            PluginIconSource.EncodedBytes("abc"),
            resolvePluginIconSource(iconFilePath = "   ", iconBase64 = " abc "),
        )
        assertEquals(
            PluginIconSource.Fallback,
            resolvePluginIconSource(iconFilePath = null, iconBase64 = "  "),
        )

        // Valid PNG, WebP, and JPEG magic bytes pass decoding
        val png = minimalPngBytes()
        val pngBase64 = Base64.getEncoder().encodeToString(png)
        assertArrayEquals(png, decodePluginIconBase64(pngBase64))
        assertArrayEquals(png, decodePluginIconBase64("data:image/png;base64,$pngBase64"))

        val webp = byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0x20, 0x00, 0x00, 0x00,
            'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
            'V'.code.toByte(), 'P'.code.toByte(), '8'.code.toByte(), ' '.code.toByte(),
        )
        assertArrayEquals(webp, decodePluginIconBase64(Base64.getEncoder().encodeToString(webp)))

        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(),
            'I'.code.toByte(), 'F'.code.toByte(), 0x00, 0x01,
        )
        assertArrayEquals(jpeg, decodePluginIconBase64(Base64.getEncoder().encodeToString(jpeg)))

        // SVG, XML, corrupt Base64, empty, and oversized icons fall back to null
        val svgBase64 = Base64.getEncoder().encodeToString("<svg xmlns='http://www.w3.org/2000/svg'/>".toByteArray())
        assertNull(decodePluginIconBase64(svgBase64))
        assertNull(decodePluginIconBase64("not!!valid!!base64"))
        assertNull(decodePluginIconBase64(""))
        assertNull(decodePluginIconBase64(null))

        val oversizedPng = ByteArray(MAX_PLUGIN_ICON_BYTES + 16).also { buf ->
            png.copyInto(buf, 0)
        }
        assertNull(decodePluginIconBase64(Base64.getEncoder().encodeToString(oversizedPng)))
        assertNotNull(decodePluginIconBase64(pngBase64))
    }

    private fun minimalPngBytes(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    private fun createViewModel(
        fakeManager: PluginManager,
        getString: (Int, Array<out Any>) -> String = { resId, _ -> "res#$resId" },
    ): PluginSourceViewModel {
        val serverRepo = Proxy.newProxyInstance(
            ServerRepository::class.java.classLoader,
            arrayOf(ServerRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getServers", "servers" -> flowOf(persistentListOf<Any>())
                "getActiveServer", "activeServer" -> flowOf(null)
                else -> null
            }
        } as ServerRepository

        val libraryRepo = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, _, _ -> Unit } as LibraryRepository

        return PluginSourceViewModel(
            pluginManager = fakeManager,
            serverRepository = serverRepo,
            libraryRepository = libraryRepo,
            sessionCoordinator = ServerSessionCoordinator(
                disconnectAllConnections = {},
                stopLocalWatching = {},
                currentPlaybackServerId = { null },
                stopAndClearPlaybackQueue = {},
            ),
            readUriBytes = { Result.failure(UnsupportedOperationException("Not used")) },
            getString = getString,
            ioDispatcher = testDispatcher,
        )
    }

    private class CapturingBytesPluginManager(
        private val onPreviewBytes: suspend (ByteArray, String?, String?) -> Result<PluginPreviewInfo> = { _, _, _ ->
            Result.failure(UnsupportedOperationException())
        },
    ) : PluginManager {
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
            MutableStateFlow(persistentListOf())

        var previewBytesCalls: Int = 0
        var previewSourceCalls: Int = 0
        var lastBytes: ByteArray? = null
        var lastFileName: String? = null
        var lastSrcUrl: String? = null

        override suspend fun previewPluginFromBytes(
            bytes: ByteArray,
            fileName: String?,
            srcUrl: String?,
        ): Result<PluginPreviewInfo> {
            previewBytesCalls++
            lastBytes = bytes
            lastFileName = fileName
            lastSrcUrl = srcUrl
            return onPreviewBytes(bytes, fileName, srcUrl)
        }

        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> {
            previewSourceCalls++
            return Result.failure(UnsupportedOperationException())
        }

        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> =
            Result.failure(UnsupportedOperationException())
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }
}
