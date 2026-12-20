package com.amplayer.navidrome.ui.update

import android.content.Context
import com.amplayer.navidrome.R
import com.amplayer.navidrome.update.UpdateError
import com.amplayer.navidrome.update.UpdateErrorKind
import java.util.Locale

internal fun formatUpdateErrorMessage(context: Context, error: UpdateError): String =
    when (error.kind) {
        UpdateErrorKind.NETWORK -> context.getString(R.string.update_error_network)
        UpdateErrorKind.TIMEOUT -> context.getString(R.string.update_error_timeout)
        UpdateErrorKind.RATE_LIMITED -> context.getString(R.string.update_error_rate_limited)
        UpdateErrorKind.HTTP_ERROR -> {
            val code = error.httpCode
            if (code != null && code > 0) {
                context.getString(R.string.update_error_http, code)
            } else {
                context.getString(R.string.update_error_unknown)
            }
        }
        UpdateErrorKind.PARSE_ERROR -> context.getString(R.string.update_error_parse)
        UpdateErrorKind.NO_COMPATIBLE_APK -> {
            val tag = error.detail?.trim()?.takeIf { it.isNotEmpty() }
            if (tag != null) {
                context.getString(R.string.update_error_no_compatible_apk, tag)
            } else {
                context.getString(R.string.update_error_no_compatible_apk_generic)
            }
        }
        UpdateErrorKind.CHECKSUM_MISMATCH -> context.getString(R.string.update_error_checksum_mismatch)
        UpdateErrorKind.STORAGE_ERROR -> context.getString(R.string.update_error_storage)
        UpdateErrorKind.INSTALL_UNAVAILABLE -> context.getString(R.string.update_error_install_unavailable)
        UpdateErrorKind.UNKNOWN -> context.getString(R.string.update_error_unknown)
    }

internal fun formatUpdateByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
