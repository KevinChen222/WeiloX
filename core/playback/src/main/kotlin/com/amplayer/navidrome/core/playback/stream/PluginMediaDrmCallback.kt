package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Clean-room Media3 [MediaDrmCallback] supporting standard Android `MediaDrm` (Widevine & ClearKey)
 * over `@PluginOkHttpClient` (with [PluginOutboundUrlGuard] enforcement on license URLs) as well as
 * optional sandboxed `acquireDrmLicense(request)` delegation via [PluginDrmLicenseResolver].
 *
 * Security & privacy:
 * - Never logs DRM challenges, license payloads, server certificates, or authorization headers.
 * - Attaches `X-WeiloX-Internal-Server-Id` on direct license requests so `@PluginOkHttpClient`
 *   enforces per-plugin `networkPolicy.allowedHosts` and SSRF checks.
 * - Omits the plugin server ID tag on standard Widevine device provisioning requests so platform
 *   certificate provisioning can reach Google's provisioning endpoint without requiring plugins to
 *   enumerate provisioning hosts.
 */
@UnstableApi
internal class PluginMediaDrmCallback(
    private val serverId: ServerId,
    private val drmConfig: PluginDrmConfig,
    private val pluginOkHttpClient: OkHttpClient,
    private val drmLicenseResolver: PluginDrmLicenseResolver? = null,
    private val licenseTimeoutMs: Long = DEFAULT_LICENSE_TIMEOUT_MS,
    private val uriParser: (String) -> Uri = Uri::parse,
) : MediaDrmCallback {

    override fun executeProvisionRequest(
        uuid: UUID,
        request: ExoMediaDrm.ProvisionRequest,
    ): MediaDrmCallback.Response {
        val defaultUrl = request.defaultUrl.trim()
        val separator = if ('?' in defaultUrl) "&" else "?"
        val signedPayload = String(request.data, Charsets.UTF_8)
        val provisionUrl = "$defaultUrl${separator}signedRequest=$signedPayload"
        val httpRequest = Request.Builder()
            .url(provisionUrl)
            .post(ByteArray(0).toRequestBody(OCTET_STREAM_MEDIA_TYPE))
            .build()
        return MediaDrmCallback.Response(
            executeHttpPost(
                httpRequest = httpRequest,
                fallbackUriString = defaultUrl,
                stage = "provisioning",
            ),
        )
    }

    override fun executeKeyRequest(
        uuid: UUID,
        request: ExoMediaDrm.KeyRequest,
    ): MediaDrmCallback.Response {
        if (drmConfig.usePluginLicenseHook) {
            return MediaDrmCallback.Response(executePluginHookKeyRequest(uuid, request))
        }
        val targetUrl = drmConfig.licenseUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.licenseServerUrl.trim().takeIf { it.isNotEmpty() }
            ?: throw createCallbackException(
                uriString = "about:blank",
                cause = IllegalStateException("DRM license URL is missing"),
            )

        val defaultContentType = if (uuid == C.CLEARKEY_UUID) {
            JSON_MEDIA_TYPE
        } else {
            OCTET_STREAM_MEDIA_TYPE
        }
        val guardedHeaders = PluginOutboundUrlGuard.attachInternalServerIdHeader(
            headers = drmConfig.licenseHeaders,
            serverId = serverId,
        )
        val hasExplicitContentType = guardedHeaders.keys.any { it.equals("Content-Type", ignoreCase = true) }
        val builder = Request.Builder()
            .url(targetUrl)
            .post(request.data.toRequestBody(if (hasExplicitContentType) null else defaultContentType))
        for ((name, value) in guardedHeaders) {
            if (name.isNotBlank()) {
                builder.header(name, value)
            }
        }
        return MediaDrmCallback.Response(
            executeHttpPost(
                httpRequest = builder.build(),
                fallbackUriString = targetUrl,
                stage = "license",
            ),
        )
    }

    private fun executePluginHookKeyRequest(
        uuid: UUID,
        request: ExoMediaDrm.KeyRequest,
    ): ByteArray {
        val resolver = drmLicenseResolver?.takeIf { it.supports(serverId) }
            ?: throw createCallbackException(
                uriString = drmConfig.licenseUrl ?: "plugin://${serverId.value}/drm",
                cause = IllegalStateException("Plugin DRM license resolver is unavailable"),
            )
        val scheme = when (uuid) {
            C.CLEARKEY_UUID -> PluginDrmScheme.CLEARKEY
            else -> drmConfig.scheme
        }
        val licenseRequest = PluginDrmLicenseRequest(
            scheme = scheme,
            keyRequestBase64 = Base64.getEncoder().encodeToString(request.data),
            defaultUrl = request.licenseServerUrl.takeIf { it.isNotBlank() } ?: drmConfig.licenseUrl,
            requestType = mapKeyRequestType(request.requestType),
            contextJson = drmConfig.keyRequestContextJson,
        )
        val result = try {
            runBlocking {
                withTimeout(licenseTimeoutMs) {
                    resolver.acquireDrmLicense(serverId, licenseRequest)
                }
            }
        } catch (t: Throwable) {
            throw createCallbackException(
                uriString = "plugin://${serverId.value}/drm",
                cause = IOException("DRM license hook failed (${t.javaClass.simpleName})", t),
            )
        }
        return result.getOrElse { error ->
            throw createCallbackException(
                uriString = "plugin://${serverId.value}/drm",
                cause = IOException("DRM license hook rejected (${error.javaClass.simpleName})", error),
            )
        }
    }

    private fun executeHttpPost(
        httpRequest: Request,
        fallbackUriString: String,
        stage: String,
    ): ByteArray {
        return try {
            pluginOkHttpClient.newCall(httpRequest).execute().use { response ->
                val bytes = response.body.bytes()
                if (!response.isSuccessful) {
                    throw MediaDrmCallbackException(
                        DataSpec(safeUri(fallbackUriString)),
                        safeUri(fallbackUriString),
                        response.headers.toMultimap(),
                        bytes.size.toLong(),
                        IOException("DRM $stage request failed with HTTP ${response.code}"),
                    )
                }
                bytes
            }
        } catch (e: MediaDrmCallbackException) {
            throw e
        } catch (t: Throwable) {
            throw createCallbackException(
                uriString = fallbackUriString,
                cause = IOException("DRM $stage network failure (${t.javaClass.simpleName})", t),
            )
        }
    }

    private fun createCallbackException(
        uriString: String,
        cause: Throwable,
    ): MediaDrmCallbackException {
        val uri = safeUri(uriString)
        return MediaDrmCallbackException(
            DataSpec(uri),
            uri,
            emptyMap(),
            0L,
            cause,
        )
    }

    private fun safeUri(raw: String): Uri =
        runCatching { uriParser(raw) }.getOrNull() ?: Uri.EMPTY

    companion object {
        const val DEFAULT_LICENSE_TIMEOUT_MS: Long = 20_000L
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        internal fun mapKeyRequestType(requestType: Int): String = when (requestType) {
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_INITIAL -> "initial"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_RENEWAL -> "renewal"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_RELEASE -> "release"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_NONE -> "none"
            ExoMediaDrm.KeyRequest.REQUEST_TYPE_UPDATE -> "update"
            else -> "unknown"
        }
    }
}

@UnstableApi
internal object PluginDrmSessionManagerFactory {
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun uuidFor(scheme: PluginDrmScheme): UUID = when (scheme) {
        PluginDrmScheme.WIDEVINE -> C.WIDEVINE_UUID
        PluginDrmScheme.CLEARKEY -> C.CLEARKEY_UUID
    }

    fun decodeServerCertificate(rawBase64: String?): ByteArray? {
        val cleaned = rawBase64?.replace(WHITESPACE_REGEX, "")?.takeIf { it.isNotEmpty() } ?: return null
        val standard = cleaned.replace('-', '+').replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            else -> standard
        }
        return runCatching { Base64.getDecoder().decode(padded) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    fun create(
        drmConfig: PluginDrmConfig,
        callback: MediaDrmCallback,
    ): DrmSessionManager {
        val uuid = uuidFor(drmConfig.scheme)
        val serverCertificateBytes = decodeServerCertificate(drmConfig.serverCertificateBase64)
        val provider = if (serverCertificateBytes != null && uuid == C.WIDEVINE_UUID) {
            ExoMediaDrm.Provider { requestedUuid ->
                val mediaDrm = FrameworkMediaDrm.newInstance(requestedUuid)
                if (requestedUuid == C.WIDEVINE_UUID) {
                    runCatching {
                        mediaDrm.setPropertyByteArray("serviceCertificate", serverCertificateBytes)
                    }
                }
                mediaDrm
            }
        } else {
            FrameworkMediaDrm.DEFAULT_PROVIDER
        }
        return DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(uuid, provider)
            .setMultiSession(drmConfig.multiSession)
            .build(callback)
    }
}
