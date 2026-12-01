package com.amplayer.navidrome.core.subsonic.auth

import com.amplayer.navidrome.core.model.AppBrand
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Builds Subsonic / OpenSubsonic authentication and protocol parameters.
 *
 * Plaintext password parameter (`p=`) is never generated.
 */
object SubsonicAuthGenerator {
    const val CLIENT_NAME = AppBrand.NAME
    const val API_VERSION = OpenSubsonicCapabilities.DEFAULT_SUBSONIC_API_VERSION
    const val RESPONSE_FORMAT = "json"
    const val DEFAULT_SALT_LENGTH = 16

    private const val SALT_ALPHABET =
        "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val secureRandom = SecureRandom()

    fun generateSalt(length: Int = DEFAULT_SALT_LENGTH): String {
        require(length >= 12) { "Subsonic salt length must be >= 12 characters" }
        val chars = CharArray(length)
        for (i in 0 until length) {
            chars[i] = SALT_ALPHABET[secureRandom.nextInt(SALT_ALPHABET.length)]
        }
        return String(chars)
    }

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val v = byte.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString()
    }

    fun buildUnauthenticatedParams(): List<Pair<String, String>> = listOf(
        "v" to API_VERSION,
        "c" to CLIENT_NAME,
        "f" to RESPONSE_FORMAT,
    )

    fun buildAuthenticatedParams(
        username: String,
        secret: String,
        authMode: AuthMode,
        saltProvider: () -> String = { generateSalt() },
    ): List<Pair<String, String>> = when (authMode) {
        AuthMode.SUBSONIC_TOKEN_SALT -> {
            val salt = saltProvider()
            require(salt.length >= 12) { "Generated salt must be at least 12 characters" }
            val token = md5Hex(secret + salt)
            listOf(
                "u" to username,
                "t" to token,
                "s" to salt,
                "v" to API_VERSION,
                "c" to CLIENT_NAME,
                "f" to RESPONSE_FORMAT,
            )
        }

        AuthMode.OPEN_SUBSONIC_API_KEY -> {
            listOf(
                "apiKey" to secret,
                "v" to API_VERSION,
                "c" to CLIENT_NAME,
                "f" to RESPONSE_FORMAT,
            )
        }
    }

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7', '8', '9',
        'a', 'b', 'c', 'd', 'e', 'f',
    )
}
