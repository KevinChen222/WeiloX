package com.amplayer.navidrome.core.pluginruntime

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.media.AndroidDeviceAudioCapabilitiesProvider
import com.amplayer.navidrome.core.pluginruntime.media.buildDeviceAudioCapabilities
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.source.StreamResolutionHints
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Stage4DrmAndLoopbackRuntimeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val passthroughCipher = object : PluginSecretCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String = ciphertext
    }

    private fun createRuntime(
        allowLoopbackForTests: Boolean = false,
        limits: PluginWatchdogLimits = PluginWatchdogLimits(),
        dns: Dns? = null,
        proxySelectorProvider: () -> ProxySelector? = ProxySelector::getDefault,
        deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities = { DeviceAudioCapabilities() },
    ): Triple<DefaultPluginManager, OkHttpPluginHttpProxy, InProcessQuickJsEngine> {
        val fileStore = PluginEncryptedFileStore(File(tempFolder.root, "plugins"), passthroughCipher)
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val baseClient = OkHttpPluginHttpProxy.createDefaultPluginOkHttpClient()
        val httpProxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = cookieRegistry,
            baseClient = baseClient,
            allowLoopbackForTests = allowLoopbackForTests,
            dns = dns ?: baseClient.dns,
            proxySelectorProvider = proxySelectorProvider,
        )
        val jsEngine = InProcessQuickJsEngine(httpProxy = httpProxy)
        val storage = PluginEncryptedStorage(fileStore)
        val userVarsStore = PluginUserVariablesStore(fileStore)
        val mfAdapter = MusicFreePluginAdapter(
            jsEngine = jsEngine,
            limits = limits,
            encryptedStorage = storage,
            deviceAudioCapabilitiesProvider = deviceAudioCapabilitiesProvider,
        )
        val lxAdapter = LxEnhancerAdapter(jsEngine = jsEngine, limits = limits, encryptedStorage = storage)
        val authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = userVarsStore,
        )
        val manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = jsEngine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            encryptedStorage = storage,
            deviceAudioCapabilitiesProvider = deviceAudioCapabilitiesProvider,
        )
        return Triple(manager, httpProxy, jsEngine)
    }

    @Test
    fun getMediaSourceParsesHlsDrmConfigEnforcesAllowlistAndExecutesAcquireDrmLicenseHook() = runBlocking {
        val licenseServer = MockWebServer()
        val expectedLicenseBytes = "widevine-license-response-bytes".toByteArray()
        val expectedLicenseB64 = Base64.getEncoder().encodeToString(expectedLicenseBytes)
        licenseServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"license":"$expectedLicenseB64"}"""),
        )
        licenseServer.start()
        try {
            val (manager, _, _) = createRuntime(allowLoopbackForTests = false)
            val port = licenseServer.port
            val script = """
                const axios = require('axios');
                module.exports = {
                  platform: 'Stage4DrmDemo',
                  version: '1.0.0',
                  networkPolicy: {
                    allowedHosts: ['127.0.0.1', 'cdn.example.com', 'lic.example.com'],
                    allowPrivateNetwork: true
                  },
                  async getMediaSource(item, quality) {
                    if (item.id === 'blocked-lic') {
                      return {
                        url: 'https://cdn.example.com/track/master.m3u8',
                        streamFormat: 'hls',
                        drm: {
                          scheme: 'widevine',
                          licenseUrl: 'https://evil.unlisted.example/license'
                        }
                      };
                    }
                    return {
                      url: 'https://cdn.example.com/track/master.m3u8',
                      mimeType: 'application/vnd.apple.mpegurl',
                      streamFormat: 'hls',
                      audioByteCachePolicy: 'allow',
                      drm: {
                        scheme: 'widevine',
                        licenseUrl: 'https://lic.example.com/wv',
                        headers: { 'X-Drm-Token': 'opaque-token' },
                        serverCertificateBase64: 'c2VydmVyLWNlcnQ=',
                        multiSession: true,
                        usePluginLicenseHook: true,
                        context: { trackKey: item.id }
                      }
                    };
                  },
                  async acquireDrmLicense(req) {
                    if (req.scheme !== 'widevine') throw new Error('unexpected scheme');
                    if (req.requestType !== 'initial') throw new Error('unexpected requestType');
                    const res = await axios.post('http://127.0.0.1:$port/license', {
                      challenge: req.keyRequestBase64,
                      trackKey: req.context.trackKey
                    });
                    return { licenseBase64: res.data.license };
                  }
                };
            """.trimIndent()

            val preview = manager.previewPluginFromSource(script).getOrThrow()
            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
            val serverId = installed.serverId

            val song = Song(
                id = "track-drm-1",
                serverId = serverId,
                title = "DRM Track",
                displayArtist = "Artist",
            )
            val resolved = manager.resolveStream(song, AudioQualityTier.LOSSLESS)
            assertNotNull(resolved)
            assertEquals(StreamMediaFormat.HLS, resolved!!.streamFormat)
            assertEquals(StreamMediaFormat.HLS, resolved.effectiveStreamFormat)
            assertEquals(StreamCachePolicy.NO_STORE, resolved.cachePolicy)
            assertFalse("DRM stream must never allow URL cache", resolved.allowUrlCache)
            assertEquals(StreamCachePolicy.ALLOW, resolved.audioByteCachePolicy)
            assertFalse("DRM stream must disable plaintext byte cache", resolved.allowAudioByteCache)
            assertFalse("DRM stream must disable download", resolved.allowDownload)
            assertFalse("DRM stream must disable effectiveAllowDownload", resolved.effectiveAllowDownload)
            assertFalse("DRM stream must disable progressive preload", resolved.effectiveAllowPreload)
            assertTrue("DRM HLS stream defaults to allowing adaptive prewarm", resolved.allowPreload)
            assertTrue("DRM HLS stream defaults to effectiveAllowAdaptivePrewarm", resolved.effectiveAllowAdaptivePrewarm)
            assertTrue("DRM HLS stream with ALLOW policy permits encrypted segment cache", resolved.allowEncryptedSegmentCache)
            assertNotNull(resolved.drm)
            assertEquals(PluginDrmScheme.WIDEVINE, resolved.drm!!.scheme)
            assertEquals("https://lic.example.com/wv", resolved.drm!!.licenseUrl)
            assertEquals("opaque-token", resolved.drm!!.licenseHeaders["X-Drm-Token"])
            assertEquals("c2VydmVyLWNlcnQ=", resolved.drm!!.serverCertificateBase64)
            assertTrue(resolved.drm!!.multiSession)
            assertTrue(resolved.drm!!.usePluginLicenseHook)

            val licenseResult = manager.acquireDrmLicense(
                serverId = serverId,
                request = PluginDrmLicenseRequest(
                    scheme = PluginDrmScheme.WIDEVINE,
                    keyRequestBase64 = Base64.getEncoder().encodeToString("challenge-bytes".toByteArray()),
                    defaultUrl = "https://lic.example.com/wv",
                    requestType = "initial",
                    contextJson = """{"trackKey":"track-drm-1"}""",
                ),
            )
            assertTrue("acquireDrmLicense failed: ${licenseResult.exceptionOrNull()}", licenseResult.isSuccess)
            assertArrayEquals(expectedLicenseBytes, licenseResult.getOrThrow())

            val recordedReq = licenseServer.takeRequest()
            assertEquals("/license", recordedReq.path)
            val bodyStr = recordedReq.body.readUtf8()
            assertTrue(bodyStr.contains("track-drm-1"))

            // Disallowed licenseUrl host must throw PluginSourceException(UNSUPPORTED)
            val blockedSong = song.copy(id = "blocked-lic")
            try {
                manager.resolveStream(blockedSong, AudioQualityTier.HIGH, forceRefresh = true)
                fail("Expected PluginSourceException for blocked DRM licenseUrl")
            } catch (ex: PluginSourceException) {
                assertEquals(PluginErrorCode.UNSUPPORTED, ex.code)
            }
        } finally {
            licenseServer.shutdown()
        }
    }

    @Test
    fun jsShimsSupportBase64urlAndCryptoJsRandomAndHmacSha256() = runBlocking {
        val (_, _, jsEngine) = createRuntime()
        val eval = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = "shim_check",
                mode = PluginEvalMode.EVAL_RAW,
                scriptCode = """
                    const crypto = require('crypto-js');
                    const headerB64u = Buffer.from(JSON.stringify({ kid: 'WebPlayKid' })).toString('base64url');
                    const decoded = JSON.parse(Buffer.from(headerB64u, 'base64url').toString('utf8'));
                    const nonce = crypto.lib.WordArray.random(16).toString();
                    const mac = crypto.HmacSHA256('payload', 'secret-key').toString();
                    const b64uCrypto = crypto.enc.Base64url.stringify(crypto.enc.Utf8.parse('hello?world/test+1'));
                    const roundtrip = crypto.enc.Utf8.stringify(crypto.enc.Base64url.parse(b64uCrypto));
                    return {
                      kid: decoded.kid,
                      nonceLen: nonce.length,
                      macLen: mac.length,
                      b64uNoUnsafeChars: !/[+/=]/.test(b64uCrypto),
                      roundtrip
                    };
                """.trimIndent(),
            ),
        )
        assertTrue("Eval failed: ${eval.errorMessage}", eval.ok)
        val out = eval.resultJson.orEmpty()
        assertTrue(out.contains("\"kid\":\"WebPlayKid\""))
        assertTrue(out.contains("\"nonceLen\":32"))
        assertTrue(out.contains("\"macLen\":64"))
        assertTrue(out.contains("\"b64uNoUnsafeChars\":true"))
        assertTrue(out.contains("\"roundtrip\":\"hello?world/test+1\""))
    }

    @Test
    fun okHttpPluginHttpProxyBypassesProxyForLoopbackAndSanitizesEconnrefused() = runBlocking {
        val externalProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("10.0.0.2", 8888))
        val fakeSystemSelector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = listOf(externalProxy)
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        }
        val selector = OkHttpPluginHttpProxy.createLoopbackBypassProxySelector { fakeSystemSelector }
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://127.0.0.1:17861/rpc")))
        assertEquals(listOf(externalProxy), selector.select(URI("https://api.example.com/v1")))

        val (_, httpProxy, _) = createRuntime(allowLoopbackForTests = false)
        httpProxy.updatePluginNetworkPolicy(
            pluginId = "local_helper_plugin",
            policy = PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true),
        )
        val closedPort = ServerSocket(0).use { it.localPort }
        val response = httpProxy.execute(
            PluginHttpRequest(
                pluginId = "local_helper_plugin",
                requestId = "req-1",
                url = "http://127.0.0.1:$closedPort/audio/secret_ticket_token_999.m4a",
                method = "GET",
                timeoutMs = 3_000L,
            ),
        )
        assertEquals(0, response.status)
        assertFalse("URL must not leak ticket path", response.url.orEmpty().contains("secret_ticket_token_999"))
        assertFalse("Error must not leak ticket path", response.error.orEmpty().contains("secret_ticket_token_999"))
        assertTrue(
            response.error == PluginLocalHelperUnavailableException.MESSAGE_ZH ||
                response.error == PluginLocalHelperUnavailableException.MESSAGE_EN,
        )
    }

    @Test
    fun savingUserVariablesBumpsAuthRevisionAndInvalidatesStreamCache() = runBlocking {
        val (manager, _, _) = createRuntime()
        val script = """
            module.exports = {
              platform: 'Stage4AuthInvalidationDemo',
              version: '1.0.0',
              userVariables: [{ key: 'pair', name: 'Pair', type: 'password', secret: true }],
              async getMediaSource(item) {
                const pair = (env.getUserVariables().pair || '').trim();
                if (!pair) {
                  return {
                    url: 'https://preview.example.com/30s.m4a',
                    isPreview: true,
                    cacheControl: 'allow'
                  };
                }
                return {
                  url: 'https://full.example.com/lossless.m4a',
                  isPreview: false,
                  quality: 'lossless',
                  cacheControl: 'allow'
                };
              }
            };
        """.trimIndent()
        val preview = manager.previewPluginFromSource(script).getOrThrow()
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
        val song = Song(id = "s1", serverId = installed.serverId, title = "Song", displayArtist = "Artist")

        val revBefore = manager.authRevision.value
        val first = manager.resolveStream(song, AudioQualityTier.LOSSLESS)!!
        assertTrue(first.isPreview)
        assertEquals("https://preview.example.com/30s.m4a", first.uri)

        manager.saveUserVariables(installed.pluginId, mapOf("pair" to "17861:0123456789abcdef")).getOrThrow()
        assertTrue(manager.authRevision.value > revBefore)

        val second = manager.resolveStream(song, AudioQualityTier.LOSSLESS)!!
        assertFalse(second.isPreview)
        assertEquals("https://full.example.com/lossless.m4a", second.uri)
    }

    @Test
    fun acquireDrmLicenseForwardsOptionalPerKeyFieldsAndValidatesMissingHookEagerly() = runBlocking {
        val licenseServer = MockWebServer()
        val expectedLicense = "per-key-license-payload".toByteArray()
        val expectedLicenseB64 = Base64.getEncoder().encodeToString(expectedLicense)
        licenseServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"licenseBase64":"$expectedLicenseB64"}"""),
        )
        licenseServer.start()
        try {
            val (manager, _, _) = createRuntime()
            val port = licenseServer.port
            val validScript = """
                const axios = require('axios');
                module.exports = {
                  platform: 'DrmPerKeyFieldsDemo',
                  version: '1.0.0',
                  networkPolicy: { allowedHosts: ['127.0.0.1', 'cdn.example.com'], allowPrivateNetwork: true },
                  async getMediaSource(item, quality, options) {
                    return {
                      url: options.forceRefresh
                        ? 'https://cdn.example.com/refreshed/master.m3u8'
                        : 'https://cdn.example.com/initial/master.m3u8',
                      streamFormat: 'hls',
                      drm: {
                        scheme: 'widevine',
                        multiSession: true,
                        usePluginLicenseHook: true,
                        context: { trackId: item.id }
                      }
                    };
                  },
                  async acquireDrmLicense(req) {
                    const res = await axios.post('http://127.0.0.1:$port/lic', {
                      scheme: req.scheme,
                      keyRequestBase64: req.keyRequestBase64,
                      defaultUrl: req.defaultUrl,
                      requestType: req.requestType,
                      context: req.context,
                      licenseUrl: req.licenseUrl,
                      keyServerUrl: req.keyServerUrl,
                      initDataBase64: req.initDataBase64,
                      keyIds: req.keyIds
                    });
                    return res.data;
                  }
                };
            """.trimIndent()
            val installed = manager.confirmInstallPlugin(manager.previewPluginFromSource(validScript).getOrThrow()).getOrThrow().plugin
            val song = Song(id = "s-per-key", serverId = installed.serverId, title = "Track", displayArtist = "Artist")

            // Verify options.forceRefresh propagation
            val initial = manager.resolveStream(song, AudioQualityTier.HIGH, forceRefresh = false)!!
            assertEquals("https://cdn.example.com/initial/master.m3u8", initial.uri)
            val refreshed = manager.resolveStream(song, AudioQualityTier.HIGH, forceRefresh = true)!!
            assertEquals("https://cdn.example.com/refreshed/master.m3u8", refreshed.uri)

            // Verify all per-key fields reach JS acquireDrmLicense
            val licResult = manager.acquireDrmLicense(
                serverId = installed.serverId,
                request = PluginDrmLicenseRequest(
                    scheme = PluginDrmScheme.WIDEVINE,
                    keyRequestBase64 = "Y2hhbGxlbmdl",
                    defaultUrl = "https://key.example.com/k1",
                    requestType = "initial",
                    contextJson = """{"trackId":"s-per-key"}""",
                    licenseUrl = "https://stream.example.com/wv",
                    keyServerUrl = "https://key.example.com/k1",
                    initDataBase64 = "cHNzaA==",
                    keyIds = listOf("00112233445566778899aabbccddeeff"),
                ),
            )
            assertTrue("Expected success, got ${licResult.exceptionOrNull()}", licResult.isSuccess)
            assertArrayEquals(expectedLicense, licResult.getOrThrow())
            val body = licenseServer.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
            assertTrue(body.contains("\"licenseUrl\":\"https://stream.example.com/wv\""))
            assertTrue(body.contains("\"keyServerUrl\":\"https://key.example.com/k1\""))
            assertTrue(body.contains("\"initDataBase64\":\"cHNzaA==\""))
            assertTrue(body.contains("\"keyIds\":[\"00112233445566778899aabbccddeeff\"]"))

            // Eager validation: usePluginLicenseHook=true without exported acquireDrmLicense throws UNSUPPORTED
            val missingHookScript = """
                module.exports = {
                  platform: 'DrmMissingHookDemo',
                  version: '1.0.0',
                  async getMediaSource() {
                    return {
                      url: 'https://cdn.example.com/master.m3u8',
                      streamFormat: 'hls',
                      drm: { scheme: 'widevine', usePluginLicenseHook: true }
                    };
                  }
                };
            """.trimIndent()
            val missingHookPlugin = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(missingHookScript).getOrThrow(),
            ).getOrThrow().plugin
            try {
                manager.resolveStream(
                    Song(id = "s-missing", serverId = missingHookPlugin.serverId, title = "Track", displayArtist = "Artist"),
                    AudioQualityTier.HIGH,
                )
                fail("Expected PluginSourceException(UNSUPPORTED) when acquireDrmLicense hook is missing")
            } catch (ex: PluginSourceException) {
                assertEquals(PluginErrorCode.UNSUPPORTED, ex.code)
            }
        } finally {
            licenseServer.shutdown()
        }
    }

    @Test
    fun resolveStreamMapsWatchdogTimeoutToTimeoutExceptionAndPropagatesCancellation() = runBlocking {
        val slowServer = MockWebServer()
        val cancelStreamEntered = CountDownLatch(1)
        val cancelLicEntered = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        slowServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                when (request.path) {
                    "/slow-cancel-stream" -> cancelStreamEntered.countDown()
                    "/slow-cancel-lic" -> cancelLicEntered.countDown()
                }
                releaseServer.await(5, TimeUnit.SECONDS)
                return MockResponse().setResponseCode(200).setBody("""{"url":"https://cdn.example.com/a.m4a"}""")
            }
        }
        slowServer.start()
        try {
            val port = slowServer.port
            val tightLimits = PluginWatchdogLimits(singleCallTimeoutMs = 400L, totalTimeoutMs = 500L)
            val (timeoutManager, _, _) = createRuntime(limits = tightLimits)
            val script = """
                const axios = require('axios');
                module.exports = {
                  platform: 'TimeoutAndCancelDemo',
                  version: '1.0.0',
                  networkPolicy: { allowedHosts: ['127.0.0.1'], allowPrivateNetwork: true },
                  async getMediaSource(item) {
                    const path = item.id === 's-cancel' ? '/slow-cancel-stream' : '/slow-timeout';
                    const res = await axios.get('http://127.0.0.1:$port' + path, { timeout: 5000 });
                    return res.data;
                  },
                  async acquireDrmLicense() {
                    const res = await axios.get('http://127.0.0.1:$port/slow-cancel-lic', { timeout: 5000 });
                    return { licenseBase64: 'bGlj' };
                  }
                };
            """.trimIndent()
            val installed = timeoutManager.confirmInstallPlugin(
                timeoutManager.previewPluginFromSource(script).getOrThrow(),
            ).getOrThrow().plugin
            val song = Song(id = "s-timeout", serverId = installed.serverId, title = "Slow", displayArtist = "Artist")

            // 1. Watchdog timeout maps to PluginSourceException(TIMEOUT), NOT null
            try {
                timeoutManager.resolveStream(song, AudioQualityTier.HIGH)
                fail("Expected PluginSourceException(TIMEOUT)")
            } catch (ex: PluginSourceException) {
                assertEquals(PluginErrorCode.TIMEOUT, ex.code)
            }

            // 2. Coroutine cancellation propagates cleanly from both resolveStream and acquireDrmLicense
            val (cancelManager, _, _) = createRuntime()
            val installedCancel = cancelManager.confirmInstallPlugin(
                cancelManager.previewPluginFromSource(script).getOrThrow(),
            ).getOrThrow().plugin
            val cancelSong = song.copy(id = "s-cancel", serverId = installedCancel.serverId)

            var streamCancelled = false
            val streamJob = launch(Dispatchers.IO) {
                try {
                    cancelManager.resolveStream(cancelSong, AudioQualityTier.HIGH)
                } catch (c: CancellationException) {
                    streamCancelled = true
                    throw c
                }
            }
            assertTrue(cancelStreamEntered.await(3, TimeUnit.SECONDS))
            streamJob.cancel()
            streamJob.join()
            assertTrue("resolveStream must rethrow CancellationException", streamCancelled)

            var licCancelled = false
            val licJob = launch(Dispatchers.IO) {
                try {
                    cancelManager.acquireDrmLicense(
                        serverId = installedCancel.serverId,
                        request = PluginDrmLicenseRequest(
                            scheme = PluginDrmScheme.WIDEVINE,
                            keyRequestBase64 = "Y2hhbGxlbmdl",
                        ),
                    )
                } catch (c: CancellationException) {
                    licCancelled = true
                    throw c
                }
            }
            assertTrue(cancelLicEntered.await(3, TimeUnit.SECONDS))
            licJob.cancel()
            licJob.join()
            assertTrue("acquireDrmLicense must rethrow CancellationException", licCancelled)
        } finally {
            releaseServer.countDown()
            slowServer.shutdown()
        }
    }

    @Test
    fun okHttpProxyExemptsProxyHostnameTreatsManifestMimesAsTextAndIsolatesEvalCancellation() = runBlocking {
        // 1. HLS/DASH manifest MIME types are decoded as text (not binary base64)
        assertFalse(OkHttpPluginHttpProxy.isBinaryContentType("application/vnd.apple.mpegurl"))
        assertFalse(OkHttpPluginHttpProxy.isBinaryContentType("application/x-mpegurl; charset=utf-8"))
        assertFalse(OkHttpPluginHttpProxy.isBinaryContentType("audio/mpegurl"))
        assertFalse(OkHttpPluginHttpProxy.isBinaryContentType("audio/x-mpegurl"))
        assertFalse(OkHttpPluginHttpProxy.isBinaryContentType("application/dash+xml"))
        assertTrue(OkHttpPluginHttpProxy.isBinaryContentType("application/octet-stream"))

        // 2. Proxy hostname exemption in OkHttpPluginHttpProxy while target DNS rebinding remains blocked
        val proxyServer = MockWebServer()
        proxyServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                .setBody("#EXTM3U\n#EXT-X-VERSION:7\n"),
        )
        proxyServer.start()
        try {
            val hostnameProxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("proxy.corp.local", proxyServer.port),
            )
            var useProxy = true
            val fakeSelector = object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> =
                    if (useProxy) listOf(hostnameProxy) else listOf(Proxy.NO_PROXY)

                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
            }
            val fakeDns = Dns { hostname ->
                when (hostname.lowercase()) {
                    "proxy.corp.local", "rebind.example.com" ->
                        listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            }
            val (_, httpProxy, _) = createRuntime(
                dns = fakeDns,
                proxySelectorProvider = { fakeSelector },
            )
            httpProxy.updatePluginNetworkPolicy(
                pluginId = "proxy_test_plugin",
                policy = PluginNetworkPolicy(
                    allowedHosts = listOf("cdn.example.com", "rebind.example.com"),
                    allowPrivateNetwork = false,
                ),
            )

            val manifestResp = httpProxy.execute(
                PluginHttpRequest(
                    pluginId = "proxy_test_plugin",
                    requestId = "r-manifest",
                    url = "http://cdn.example.com/master.m3u8",
                    responseType = "auto",
                ),
            )
            assertEquals(200, manifestResp.status)
            assertEquals("#EXTM3U\n#EXT-X-VERSION:7\n", manifestResp.bodyText)
            assertNull("HLS manifest MIME should not base64-encode response", manifestResp.bodyBase64)

            // Direct target DNS rebinding to 127.0.0.1 must remain blocked
            useProxy = false
            val rebindResp = httpProxy.execute(
                PluginHttpRequest(
                    pluginId = "proxy_test_plugin",
                    requestId = "r-rebind",
                    url = "http://rebind.example.com:${proxyServer.port}/secret",
                ),
            )
            assertEquals(0, rebindResp.status)
            assertTrue("Expected SSRF block error, got: ${rebindResp.error}", rebindResp.error.orEmpty().contains("SSRF"))
        } finally {
            proxyServer.shutdown()
        }

        // 3. Per-eval cancellation (cancelEval) does NOT abort sibling concurrent eval HTTP for same plugin
        val concurrentServer = MockWebServer()
        val evalAEntered = CountDownLatch(1)
        val evalBEntered = CountDownLatch(1)
        val releaseEvalB = CountDownLatch(1)
        val releaseEvalA = CountDownLatch(1)
        concurrentServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/eval-a" -> {
                    evalAEntered.countDown()
                    releaseEvalA.await(5, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(200).setBody("a-done")
                }
                "/eval-b" -> {
                    evalBEntered.countDown()
                    releaseEvalB.await(5, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(200).setBody("b-ok")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        concurrentServer.start()
        try {
            val (_, httpProxy, jsEngine) = createRuntime()
            httpProxy.updatePluginNetworkPolicy(
                pluginId = "concurrent_plugin",
                policy = PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true),
            )
            val port = concurrentServer.port
            val evalAJob = launch(Dispatchers.IO) {
                jsEngine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "concurrent_plugin",
                        evalId = "eval-a",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "const axios = require('axios'); return axios.get('http://127.0.0.1:$port/eval-a', { timeout: 5000 }).then(r => r.data);",
                    ),
                )
            }
            val evalBDeferred = async(Dispatchers.IO) {
                jsEngine.evaluate(
                    PluginJsEvalRequest(
                        pluginId = "concurrent_plugin",
                        evalId = "eval-b",
                        mode = PluginEvalMode.EVAL_RAW,
                        scriptCode = "const axios = require('axios'); return axios.get('http://127.0.0.1:$port/eval-b', { timeout: 5000 }).then(r => r.data);",
                    ),
                )
            }

            assertTrue(evalAEntered.await(3, TimeUnit.SECONDS))
            assertTrue(evalBEntered.await(3, TimeUnit.SECONDS))

            // Cancel ONLY eval A while eval B is still in flight on the same plugin!
            evalAJob.cancel()
            evalAJob.join()

            releaseEvalB.countDown()
            val evalBResult = evalBDeferred.await()
            assertTrue("Cancelling eval A must not abort eval B: ${evalBResult.errorMessage}", evalBResult.ok)
            assertEquals("\"b-ok\"", evalBResult.resultJson)
        } finally {
            releaseEvalA.countDown()
            releaseEvalB.countDown()
            concurrentServer.shutdown()
        }
    }

    @Test
    fun urlShimLowercasesHostnamePerWhatwgSpec() = runBlocking {
        val (_, _, jsEngine) = createRuntime()
        val eval = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = "url_case_check",
                mode = PluginEvalMode.EVAL_RAW,
                scriptCode = """
                    const u = new URL('HTTPS://CDN.EXAMPLE.COM:8443/Track/CaseSensitive?Key=Val#Frag');
                    return {
                      protocol: u.protocol,
                      hostname: u.hostname,
                      host: u.host,
                      origin: u.origin,
                      pathname: u.pathname,
                      href: u.href
                    };
                """.trimIndent(),
            ),
        )
        assertTrue("Eval failed: ${eval.errorMessage}", eval.ok)
        val out = eval.resultJson.orEmpty()
        assertTrue(out.contains("\"protocol\":\"https:\""))
        assertTrue(out.contains("\"hostname\":\"cdn.example.com\""))
        assertTrue(out.contains("\"host\":\"cdn.example.com:8443\""))
        assertTrue(out.contains("\"origin\":\"https://cdn.example.com:8443\""))
        assertTrue(out.contains("\"pathname\":\"/Track/CaseSensitive\""))
    }

    @Test
    fun buildDeviceAudioCapabilitiesMapsDolbyAlacBaselineDevicesAndCachesProbeResult() {
        val dolby = buildDeviceAudioCapabilities(
            decoderMimeTypes = listOf(
                " VIDEO/AVC ",
                "AUDIO/EAC3-JOC",
                "audio/eac3",
                "audio/ac3",
                "audio/mp4a-latm",
                "audio/ac3",
                "audio/",
                "",
            ),
            supportedDrmSchemes = listOf("Widevine", "CLEARKEY", "widevine", "unknown-drm"),
        )
        assertEquals(
            listOf("audio/ac3", "audio/eac3", "audio/eac3-joc", "audio/mp4a-latm"),
            dolby.supportedMimeTypes,
        )
        assertTrue(dolby.supportsDolbyAtmos)
        assertTrue(dolby.supportsAc3)
        assertTrue(dolby.supportsEac3)
        assertFalse(dolby.supportsAlac)
        assertEquals(listOf("clearkey", "widevine"), dolby.drmSchemes)

        val eac3Only = buildDeviceAudioCapabilities(
            decoderMimeTypes = listOf("audio/eac3", "audio/mp4a-latm"),
            supportedDrmSchemes = listOf("widevine"),
        )
        assertTrue(eac3Only.supportsDolbyAtmos)
        assertTrue(eac3Only.supportsEac3)
        assertFalse(eac3Only.supportsAc3)
        assertFalse(eac3Only.supportsAlac)

        val alacDevice = buildDeviceAudioCapabilities(
            decoderMimeTypes = listOf("audio/alac", "audio/flac", "audio/mp4a-latm"),
            supportedDrmSchemes = listOf("widevine"),
        )
        assertEquals(listOf("audio/alac", "audio/flac", "audio/mp4a-latm"), alacDevice.supportedMimeTypes)
        assertTrue(alacDevice.supportsAlac)
        assertFalse(alacDevice.supportsDolbyAtmos)
        assertFalse(alacDevice.supportsAc3)
        assertFalse(alacDevice.supportsEac3)
        assertEquals(listOf("widevine"), alacDevice.drmSchemes)

        val baselineAac = buildDeviceAudioCapabilities(
            decoderMimeTypes = listOf("audio/mp4a-latm", "audio/mpeg", "video/hevc"),
            supportedDrmSchemes = emptyList(),
        )
        assertEquals(listOf("audio/mp4a-latm", "audio/mpeg"), baselineAac.supportedMimeTypes)
        assertFalse(baselineAac.supportsDolbyAtmos)
        assertFalse(baselineAac.supportsAc3)
        assertFalse(baselineAac.supportsEac3)
        assertFalse(baselineAac.supportsAlac)
        assertTrue(baselineAac.drmSchemes.isEmpty())

        val mimeProbeCount = AtomicInteger(0)
        val drmProbeCount = AtomicInteger(0)
        val provider = AndroidDeviceAudioCapabilitiesProvider(
            codecMimeTypesProbe = {
                mimeProbeCount.incrementAndGet()
                listOf("audio/alac", "audio/mp4a-latm")
            },
            drmSchemesProbe = {
                drmProbeCount.incrementAndGet()
                listOf("widevine")
            },
        )
        val first = provider()
        val second = provider()
        assertEquals(first, second)
        assertTrue(first.supportsAlac)
        assertEquals(1, mimeProbeCount.get())
        assertEquals(1, drmProbeCount.get())
    }

    @Test
    fun getMediaSourceReceivesDeviceCapabilitiesExcludeCodecsPreferCompatibleAndForceRefresh() = runBlocking {
        val defaultCaps = DeviceAudioCapabilities(
            supportedMimeTypes = listOf("audio/alac", "audio/flac", "audio/mp4a-latm"),
            supportsDolbyAtmos = false,
            supportsAc3 = false,
            supportsEac3 = false,
            supportsAlac = true,
            drmSchemes = listOf("widevine"),
        )
        val (manager, _, _) = createRuntime(deviceAudioCapabilitiesProvider = { defaultCaps })
        val script = """
            module.exports = {
              platform: 'CapabilitiesWireDemo',
              version: '1.0.0',
              async getMediaSource(item, quality, options) {
                return {
                  url: options.preferCompatibleAudio
                    ? 'https://cdn.example.com/compatible.m4a'
                    : 'https://cdn.example.com/primary.m4a',
                  headers: {
                    'X-Captured-Options': JSON.stringify(options)
                  },
                  cacheControl: 'no-store'
                };
              }
            };
        """.trimIndent()
        val installed = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(script).getOrThrow(),
        ).getOrThrow().plugin
        val song = Song(id = "cap-1", serverId = installed.serverId, title = "Cap Track", displayArtist = "Artist")

        // 1. Legacy overload auto-populates deviceAudioCapabilities from provider
        val legacyResolved = manager.resolveStream(song, AudioQualityTier.HI_RES, forceRefresh = false)!!
        assertEquals("https://cdn.example.com/primary.m4a", legacyResolved.uri)
        val legacyOptions = Json.parseToJsonElement(legacyResolved.headers["X-Captured-Options"]!!).jsonObject
        assertEquals("hires", legacyOptions["qualityTier"]!!.jsonPrimitive.content)
        assertFalse(legacyOptions["forceRefresh"]!!.jsonPrimitive.boolean)
        assertFalse(legacyOptions["preferCompatibleAudio"]!!.jsonPrimitive.boolean)
        assertTrue(legacyOptions["excludeCodecs"]!!.jsonArray.isEmpty())
        val legacyCaps = legacyOptions["deviceAudioCapabilities"]!!.jsonObject
        assertEquals(
            listOf("audio/alac", "audio/flac", "audio/mp4a-latm"),
            legacyCaps["supportedMimeTypes"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertFalse(legacyCaps["supportsDolbyAtmos"]!!.jsonPrimitive.boolean)
        assertFalse(legacyCaps["supportsAc3"]!!.jsonPrimitive.boolean)
        assertFalse(legacyCaps["supportsEac3"]!!.jsonPrimitive.boolean)
        assertTrue(legacyCaps["supportsAlac"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("widevine"), legacyCaps["drmSchemes"]!!.jsonArray.map { it.jsonPrimitive.content })

        // 2. Hints overload forwards normalized excludeCodecs, preferCompatibleAudio, forceRefresh, and override caps
        val overrideCaps = DeviceAudioCapabilities(
            supportedMimeTypes = listOf("audio/ac3", "audio/eac3", "audio/eac3-joc", "audio/mp4a-latm"),
            supportsDolbyAtmos = true,
            supportsAc3 = true,
            supportsEac3 = true,
            supportsAlac = false,
            drmSchemes = listOf("clearkey", "widevine"),
        )
        val fallbackResolved = manager.resolveStream(
            song = song,
            qualityTier = AudioQualityTier.LOSSLESS,
            hints = StreamResolutionHints(
                forceRefresh = true,
                deviceAudioCapabilities = overrideCaps,
                excludeCodecs = listOf(" AUDIO/EAC3-JOC ", "audio/ac3", "audio/eac3-joc"),
                preferCompatibleAudio = true,
            ),
        )!!
        assertEquals("https://cdn.example.com/compatible.m4a", fallbackResolved.uri)
        val fallbackOptions = Json.parseToJsonElement(fallbackResolved.headers["X-Captured-Options"]!!).jsonObject
        assertEquals("lossless", fallbackOptions["qualityTier"]!!.jsonPrimitive.content)
        assertTrue(fallbackOptions["forceRefresh"]!!.jsonPrimitive.boolean)
        assertTrue(fallbackOptions["preferCompatibleAudio"]!!.jsonPrimitive.boolean)
        assertEquals(
            listOf("audio/ac3", "audio/eac3-joc"),
            fallbackOptions["excludeCodecs"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        val fallbackCaps = fallbackOptions["deviceAudioCapabilities"]!!.jsonObject
        assertTrue(fallbackCaps["supportsDolbyAtmos"]!!.jsonPrimitive.boolean)
        assertTrue(fallbackCaps["supportsAc3"]!!.jsonPrimitive.boolean)
        assertTrue(fallbackCaps["supportsEac3"]!!.jsonPrimitive.boolean)
        assertFalse(fallbackCaps["supportsAlac"]!!.jsonPrimitive.boolean)
        assertEquals(
            listOf("clearkey", "widevine"),
            fallbackCaps["drmSchemes"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun singleFlightDedupSeparatesExcludeCodecsAndPreferCompatibleAudioCalls() = runBlocking {
        val server = MockWebServer()
        val enteredLatchRef = AtomicReference(CountDownLatch(2))
        val releaseLatchRef = AtomicReference(CountDownLatch(1))
        val requestCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount.incrementAndGet()
                enteredLatchRef.get().countDown()
                releaseLatchRef.get().await(5, TimeUnit.SECONDS)
                val tag = request.requestUrl?.queryParameter("tag").orEmpty()
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"url":"https://cdn.example.com/$tag.m4a"}""")
            }
        }
        server.start()
        try {
            val (manager, _, _) = createRuntime()
            val port = server.port
            val script = """
                const axios = require('axios');
                module.exports = {
                  platform: 'SingleFlightHintsDemo',
                  version: '1.0.0',
                  networkPolicy: { allowedHosts: ['127.0.0.1'], allowPrivateNetwork: true },
                  async getMediaSource(item, quality, options) {
                    const ex = (options.excludeCodecs || []).join(',');
                    const pref = options.preferCompatibleAudio ? 'compat' : 'normal';
                    const tag = encodeURIComponent(pref + '_' + (ex || 'none'));
                    const res = await axios.get('http://127.0.0.1:$port/resolve?tag=' + tag, { timeout: 5000 });
                    return { url: res.data.url, cacheControl: 'allow' };
                  }
                };
            """.trimIndent()
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(script).getOrThrow(),
            ).getOrThrow().plugin
            val song = Song(id = "sf-1", serverId = installed.serverId, title = "SF Track", displayArtist = "Artist")

            // Phase 1: distinct excludeCodecs must NOT coalesce, while normalized duplicates DO coalesce
            val normalDeferred = async(Dispatchers.IO) {
                manager.resolveStream(song, AudioQualityTier.HI_RES, StreamResolutionHints())
            }
            val excludedDeferred = async(Dispatchers.IO) {
                manager.resolveStream(
                    song,
                    AudioQualityTier.HI_RES,
                    StreamResolutionHints(excludeCodecs = listOf("audio/eac3-joc")),
                )
            }
            val excludedDuplicateDeferred = async(Dispatchers.IO) {
                manager.resolveStream(
                    song,
                    AudioQualityTier.HI_RES,
                    StreamResolutionHints(excludeCodecs = listOf(" AUDIO/EAC3-JOC ")),
                )
            }

            assertTrue(
                "Distinct excludeCodecs calls must run concurrently without coalescing",
                enteredLatchRef.get().await(5, TimeUnit.SECONDS),
            )
            releaseLatchRef.get().countDown()

            val normal = normalDeferred.await()!!
            val excluded = excludedDeferred.await()!!
            val excludedDuplicate = excludedDuplicateDeferred.await()!!
            assertEquals("https://cdn.example.com/normal_none.m4a", normal.uri)
            assertEquals("https://cdn.example.com/normal_audio/eac3-joc.m4a", excluded.uri)
            assertEquals("https://cdn.example.com/normal_audio/eac3-joc.m4a", excludedDuplicate.uri)
            assertEquals("Identical normalized excludeCodecs should coalesce into 2 total calls", 2, requestCount.get())

            // Phase 2: preferCompatibleAudio=false vs true must NOT coalesce or share URL cache
            enteredLatchRef.set(CountDownLatch(2))
            releaseLatchRef.set(CountDownLatch(1))
            val song2 = song.copy(id = "sf-2")
            val nonCompatDeferred = async(Dispatchers.IO) {
                manager.resolveStream(
                    song2,
                    AudioQualityTier.HI_RES,
                    StreamResolutionHints(
                        excludeCodecs = listOf("audio/ac3"),
                        preferCompatibleAudio = false,
                    ),
                )
            }
            val compatDeferred = async(Dispatchers.IO) {
                manager.resolveStream(
                    song2,
                    AudioQualityTier.HI_RES,
                    StreamResolutionHints(
                        excludeCodecs = listOf("audio/ac3"),
                        preferCompatibleAudio = true,
                    ),
                )
            }
            assertTrue(
                "Distinct preferCompatibleAudio calls must run concurrently without coalescing",
                enteredLatchRef.get().await(5, TimeUnit.SECONDS),
            )
            releaseLatchRef.get().countDown()

            val nonCompat = nonCompatDeferred.await()!!
            val compat = compatDeferred.await()!!
            assertEquals("https://cdn.example.com/normal_audio/ac3.m4a", nonCompat.uri)
            assertEquals("https://cdn.example.com/compat_audio/ac3.m4a", compat.uri)
            assertEquals(4, requestCount.get())

            // Cached lookup for compat must return compat URL without hitting server again
            val cachedCompat = manager.resolveStream(
                song2,
                AudioQualityTier.HI_RES,
                StreamResolutionHints(
                    excludeCodecs = listOf("audio/ac3"),
                    preferCompatibleAudio = true,
                ),
            )!!
            assertEquals("https://cdn.example.com/compat_audio/ac3.m4a", cachedCompat.uri)
            assertEquals(4, requestCount.get())
        } finally {
            releaseLatchRef.get().countDown()
            server.shutdown()
        }
    }
}
