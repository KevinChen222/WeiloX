package com.amplayer.navidrome.core.pluginruntime

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    ): Triple<DefaultPluginManager, OkHttpPluginHttpProxy, InProcessQuickJsEngine> {
        val fileStore = PluginEncryptedFileStore(File(tempFolder.root, "plugins"), passthroughCipher)
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val httpProxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = cookieRegistry,
            allowLoopbackForTests = allowLoopbackForTests,
        )
        val jsEngine = InProcessQuickJsEngine(httpProxy = httpProxy)
        val storage = PluginEncryptedStorage(fileStore)
        val userVarsStore = PluginUserVariablesStore(fileStore)
        val mfAdapter = MusicFreePluginAdapter(jsEngine = jsEngine, encryptedStorage = storage)
        val lxAdapter = LxEnhancerAdapter(jsEngine = jsEngine, encryptedStorage = storage)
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
            assertEquals(StreamCachePolicy.NO_STORE, resolved.audioByteCachePolicy)
            assertFalse("DRM stream must disable byte cache", resolved.allowAudioByteCache)
            assertFalse("DRM stream must disable download", resolved.allowDownload)
            assertFalse("DRM stream must disable preload", resolved.allowPreload)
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
}
