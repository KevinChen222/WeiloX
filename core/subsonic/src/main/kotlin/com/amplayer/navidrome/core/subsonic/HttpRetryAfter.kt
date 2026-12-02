package com.amplayer.navidrome.core.subsonic

import java.time.DateTimeException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Retry-After may be either delay-seconds or an absolute HTTP date. */
fun httpRetryAfterMillis(value: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (raw.all { it in '0'..'9' }) {
        return (raw.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L
    }
    return try {
        val deadline = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        (deadline - nowMillis).coerceAtLeast(0L)
    } catch (_: DateTimeException) {
        null
    }
}
