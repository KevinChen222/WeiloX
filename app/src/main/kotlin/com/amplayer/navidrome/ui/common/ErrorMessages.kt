package com.amplayer.navidrome.ui.common

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.subsonic.CertificatePinMismatchException
import com.amplayer.navidrome.core.subsonic.ConflictingCertificatePinException
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.subsonic.InvalidServerUrlQueryOrFragmentException
import com.amplayer.navidrome.core.subsonic.ServerIdentityConflictException
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.util.findCause
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

internal typealias StringResourceResolver = (Int, Array<out Any>) -> String

/**
 * Unified user-facing error message mapping backed by Android string resources.
 */
internal object ErrorMessages {

    fun formatDetailLoadError(
        error: Throwable,
        getString: StringResourceResolver,
        languageTag: String = Locale.getDefault().language,
    ): String {
        if (isLocalHelperConnectionRefused(error)) {
            return PluginLocalHelperUnavailableException.localizedMessage(languageTag)
        }
        val pluginError = error.findCause<PluginSourceException>()
        if (pluginError != null) {
            val customMsg = pluginError.message
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals(pluginError.code.name, ignoreCase = true) }
            return when (pluginError.code) {
                PluginErrorCode.AUTH_REQUIRED ->
                    customMsg ?: getString(R.string.plugin_error_auth_required, emptyArray())
                PluginErrorCode.AUTH_EXPIRED ->
                    customMsg ?: getString(R.string.plugin_error_auth_expired, emptyArray())
                PluginErrorCode.VERIFICATION_REQUIRED ->
                    customMsg ?: getString(R.string.plugin_error_verification_required, emptyArray())
                PluginErrorCode.SUBSCRIPTION_REQUIRED ->
                    customMsg ?: getString(R.string.plugin_error_subscription_required, emptyArray())
                PluginErrorCode.GEO_RESTRICTED ->
                    customMsg ?: getString(R.string.plugin_error_geo_restricted, emptyArray())
                PluginErrorCode.STREAM_PROTECTION_REQUIRED ->
                    customMsg ?: getString(R.string.plugin_error_stream_protection_required, emptyArray())
                PluginErrorCode.SETUP_REQUIRED ->
                    customMsg ?: getString(R.string.plugin_error_setup_required, emptyArray())
                PluginErrorCode.RATE_LIMITED ->
                    customMsg ?: getString(R.string.plugin_error_rate_limited, emptyArray())
                PluginErrorCode.UNAVAILABLE ->
                    customMsg ?: getString(R.string.plugin_error_unavailable, emptyArray())
                PluginErrorCode.UNSUPPORTED ->
                    customMsg ?: getString(R.string.plugin_error_unsupported, emptyArray())
                PluginErrorCode.INVALID_RESPONSE ->
                    customMsg ?: getString(R.string.plugin_error_invalid_response, emptyArray())
                PluginErrorCode.TIMEOUT ->
                    customMsg ?: getString(R.string.detail_load_error_timeout, emptyArray())
                PluginErrorCode.NETWORK ->
                    customMsg ?: getString(R.string.detail_load_error_network, emptyArray())
                PluginErrorCode.SCRIPT_ERROR ->
                    customMsg ?: getString(R.string.detail_load_error_generic, emptyArray())
            }
        }
        val apiError = error.findCause<SubsonicApiException>()
        return when {
            apiError?.isAuthenticationError == true ->
                getString(R.string.detail_load_error_auth, arrayOf(apiError.code))
            apiError?.code == SubsonicApiException.ERROR_NOT_FOUND ->
                getString(R.string.detail_load_error_not_found, emptyArray())
            apiError != null -> {
                val detailMsg = apiError.message?.trim()?.takeIf { it.isNotEmpty() }
                if (detailMsg != null) {
                    getString(R.string.detail_load_error_api_with_message, arrayOf<Any>(apiError.code, detailMsg))
                } else {
                    getString(R.string.detail_load_error_api, arrayOf<Any>(apiError.code))
                }
            }
            error.findCause<SocketTimeoutException>() != null ->
                getString(R.string.detail_load_error_timeout, emptyArray())
            error.findCause<UnknownHostException>() != null ||
                error.findCause<ConnectException>() != null ->
                getString(R.string.detail_load_error_unreachable, emptyArray())
            error.findCause<SSLException>() != null ->
                getString(R.string.detail_load_error_ssl, emptyArray())
            error.findCause<IOException>() != null ->
                getString(R.string.detail_load_error_network, emptyArray())
            else -> getString(R.string.detail_load_error_generic, emptyArray())
        }
    }

    internal fun isLocalHelperConnectionRefused(error: Throwable): Boolean {
        if (error.findCause<PluginLocalHelperUnavailableException>() != null) return true
        val connectEx = error.findCause<ConnectException>() ?: return false
        val msg = connectEx.message?.lowercase(Locale.ROOT).orEmpty()
        return msg.contains("127.0.0.1") || msg.contains("localhost") || msg.contains("::1")
    }

    fun formatConnectionError(
        error: Throwable,
        getString: StringResourceResolver,
    ): String {
        val apiError = error.findCause<SubsonicApiException>()
        return when {
            apiError?.isAuthenticationError == true ->
                getString(R.string.server_settings_auth_error, arrayOf(apiError.code))
            apiError != null ->
                getString(R.string.server_settings_api_error, arrayOf<Any>(apiError.code, apiError.message.orEmpty()))
            error.findCause<ServerIdentityConflictException>() != null ->
                getString(R.string.daily_recommendations_new_source_required, emptyArray())
            error.findCause<CertificatePinMismatchException>() != null ->
                getString(R.string.server_settings_pin_error, emptyArray())
            error.findCause<ConflictingCertificatePinException>() != null ->
                getString(R.string.server_settings_pin_conflict_error, emptyArray())
            error.findCause<InsecureHttpNotAllowedException>() != null ->
                getString(R.string.server_settings_http_error, emptyArray())
            error.findCause<InvalidServerUrlQueryOrFragmentException>() != null ->
                getString(R.string.server_settings_url_query_fragment_error, emptyArray())
            error.findCause<DuplicateServerUrlsException>() != null ->
                getString(R.string.server_settings_duplicate_url_error, emptyArray())
            else ->
                getString(R.string.server_settings_connection_error, arrayOf(error.javaClass.simpleName))
        }
    }
}
