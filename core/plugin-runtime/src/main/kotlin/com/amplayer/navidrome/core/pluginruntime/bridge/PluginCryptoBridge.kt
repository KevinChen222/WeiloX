package com.amplayer.navidrome.core.pluginruntime.bridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JCA cryptography and compression host bridge backing sandboxed `require('crypto-js')`
 * and `lx.utils.{crypto, zlib}` without bundling heavy JS/Node crypto implementations.
 */
class PluginCryptoBridge(
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    private val base64Encoder = Base64.getEncoder()
    private val base64Decoder = Base64.getDecoder()

    fun hashBase64(algorithm: String, dataBase64: String): String {
        val jcaAlg = when (algorithm.trim().uppercase(Locale.ROOT)) {
            "MD5" -> "MD5"
            "SHA1", "SHA-1" -> "SHA-1"
            "SHA256", "SHA-256" -> "SHA-256"
            "SHA384", "SHA-384" -> "SHA-384"
            "SHA512", "SHA-512" -> "SHA-512"
            else -> throw IllegalArgumentException("Unsupported hash algorithm: $algorithm")
        }
        val input = decodeBase64(dataBase64)
        val digest = MessageDigest.getInstance(jcaAlg).digest(input)
        return base64Encoder.encodeToString(digest)
    }

    fun hmacBase64(algorithm: String, dataBase64: String, keyBase64: String): String {
        val jcaAlg = when (algorithm.trim().uppercase(Locale.ROOT)) {
            "HMACMD5", "MD5" -> "HmacMD5"
            "HMACSHA1", "SHA1", "SHA-1" -> "HmacSHA1"
            "HMACSHA256", "SHA256", "SHA-256" -> "HmacSHA256"
            "HMACSHA384", "SHA384", "SHA-384" -> "HmacSHA384"
            "HMACSHA512", "SHA512", "SHA-512" -> "HmacSHA512"
            else -> throw IllegalArgumentException("Unsupported HMAC algorithm: $algorithm")
        }
        val keyBytes = decodeBase64(keyBase64)
        val dataBytes = decodeBase64(dataBase64)
        val mac = Mac.getInstance(jcaAlg)
        mac.init(SecretKeySpec(if (keyBytes.isEmpty()) ByteArray(1) else keyBytes, jcaAlg))
        return base64Encoder.encodeToString(mac.doFinal(dataBytes))
    }

    fun pbkdf2Base64(
        passwordBase64: String,
        saltBase64: String,
        iterations: Int,
        keyLengthBytes: Int,
        hashAlgorithm: String = "SHA1",
    ): String {
        val clampedIterations = iterations.coerceIn(1, 500_000)
        val clampedLen = keyLengthBytes.coerceIn(1, 512)
        val jcaAlg = when (hashAlgorithm.trim().uppercase(Locale.ROOT)) {
            "SHA256", "SHA-256" -> "PBKDF2WithHmacSHA256"
            "SHA512", "SHA-512" -> "PBKDF2WithHmacSHA512"
            else -> "PBKDF2WithHmacSHA1"
        }
        val passwordChars = decodeBase64(passwordBase64).toString(Charsets.UTF_8).toCharArray()
        val saltBytes = decodeBase64(saltBase64)
        val spec = PBEKeySpec(passwordChars, saltBytes, clampedIterations, clampedLen * 8)
        val derived = SecretKeyFactory.getInstance(jcaAlg).generateSecret(spec).encoded
        return base64Encoder.encodeToString(derived)
    }

    fun aesCryptBase64(
        encrypt: Boolean,
        dataBase64: String,
        keyBase64: String,
        ivBase64: String?,
        mode: String,
        padding: String,
    ): String {
        val rawData = decodeBase64(dataBase64)
        val rawKey = normalizeAesKey(decodeBase64(keyBase64))
        val normMode = normalizeAesMode(mode)
        val normPadding = normalizePadding(padding)

        val isStreamMode = normMode == "CTR" || normMode == "CFB" || normMode == "OFB" || normMode == "GCM"
        val useManualZeroPadding = !isStreamMode && normPadding == "ZEROPADDING"
        val useManualIso97971 = !isStreamMode && normPadding == "ISO97971"
        val jcaPadding = when {
            isStreamMode -> "NoPadding"
            useManualZeroPadding || useManualIso97971 -> "NoPadding"
            normPadding == "NOPADDING" -> "NoPadding"
            normPadding == "ISO10126" -> "ISO10126Padding"
            else -> "PKCS5Padding"
        }

        val inputBytes = if (encrypt) {
            when {
                useManualZeroPadding -> padZero(rawData)
                useManualIso97971 -> padIso97971(rawData)
                else -> rawData
            }
        } else {
            rawData
        }

        val cipher = Cipher.getInstance("AES/$normMode/$jcaPadding")
        val secretKey = SecretKeySpec(rawKey, "AES")
        val opMode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE

        when (normMode) {
            "ECB" -> cipher.init(opMode, secretKey)
            "GCM" -> {
                val iv = normalizeIv(ivBase64?.let(::decodeBase64), 12)
                cipher.init(opMode, secretKey, GCMParameterSpec(128, iv))
            }
            else -> {
                val iv = normalizeIv(ivBase64?.let(::decodeBase64), 16)
                cipher.init(opMode, secretKey, IvParameterSpec(iv))
            }
        }

        val output = cipher.doFinal(inputBytes)
        val finalBytes = if (!encrypt) {
            when {
                useManualZeroPadding -> unpadZero(output)
                useManualIso97971 -> unpadIso97971(output)
                else -> output
            }
        } else {
            output
        }
        return base64Encoder.encodeToString(finalBytes)
    }

    /**
     * Encrypts [dataBase64] using an RSA public key (PEM X.509 / PKCS#1) with either
     * `NOPADDING` (default for raw modular exponentiation in LX/MusicFree scripts, left-padded with zeros)
     * or `PKCS1` / `OAEP`.
     */
    fun rsaPublicEncryptBase64(
        dataBase64: String,
        publicKeyPem: String,
        padding: String = "NOPADDING",
    ): String {
        val data = decodeBase64(dataBase64)
        val publicKey = parseRsaPublicKey(publicKeyPem)
        val modulusBytes = (publicKey.modulus.bitLength() + 7) / 8

        val normPad = padding.trim().uppercase(Locale.ROOT)
        if (normPad == "NOPADDING" || normPad == "NONE" || normPad == "RAW") {
            val padded = if (data.size < modulusBytes) {
                ByteArray(modulusBytes).also { dst ->
                    System.arraycopy(data, 0, dst, modulusBytes - data.size, data.size)
                }
            } else {
                data
            }
            val m = BigInteger(1, padded)
            val c = m.modPow(publicKey.publicExponent, publicKey.modulus)
            val out = toFixedLengthUnsignedBytes(c, modulusBytes)
            return base64Encoder.encodeToString(out)
        }

        val transformation = when (normPad) {
            "OAEP", "OAEP_SHA1" -> "RSA/ECB/OAEPWithSHA-1AndMGF1Padding"
            "OAEP_SHA256" -> "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
            else -> "RSA/ECB/PKCS1Padding"
        }
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return base64Encoder.encodeToString(cipher.doFinal(data))
    }

    fun randomBytesBase64(size: Int): String {
        val clamped = size.coerceIn(0, 4096)
        val bytes = ByteArray(clamped)
        if (clamped > 0) secureRandom.nextBytes(bytes)
        return base64Encoder.encodeToString(bytes)
    }

    fun zlibDeflateBase64(dataBase64: String, raw: Boolean = false): String {
        val input = decodeBase64(dataBase64)
        val baos = ByteArrayOutputStream()
        DeflaterOutputStream(baos, Deflater(Deflater.DEFAULT_COMPRESSION, raw)).use { it.write(input) }
        return base64Encoder.encodeToString(baos.toByteArray())
    }

    fun zlibInflateBase64(dataBase64: String): String {
        val input = decodeBase64(dataBase64)
        if (input.isEmpty()) return ""
        // Try standard zlib first, then raw deflate, then gzip.
        val bytes = runCatching { inflateBounded(input, nowrap = false) }
            .recoverCatching { inflateBounded(input, nowrap = true) }
            .recoverCatching { gunzipBounded(input) }
            .getOrThrow()
        return base64Encoder.encodeToString(bytes)
    }

    fun gzipBase64(dataBase64: String): String {
        val input = decodeBase64(dataBase64)
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(input) }
        return base64Encoder.encodeToString(baos.toByteArray())
    }

    fun gunzipBase64(dataBase64: String): String {
        val input = decodeBase64(dataBase64)
        return base64Encoder.encodeToString(gunzipBounded(input))
    }

    private fun inflateBounded(input: ByteArray, nowrap: Boolean): ByteArray {
        val inflater = Inflater(nowrap)
        return try {
            InflaterInputStream(ByteArrayInputStream(input), inflater).use { stream ->
                readBounded(stream, MAX_INFLATE_BYTES)
            }
        } finally {
            inflater.end()
        }
    }

    private fun gunzipBounded(input: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(input)).use { stream ->
            readBounded(stream, MAX_INFLATE_BYTES)
        }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            require(total <= maxBytes) { "Decompressed payload exceeded $maxBytes byte limit" }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun parseRsaPublicKey(pem: String): RSAPublicKey {
        val trimmed = pem.trim()
        val isPkcs1 = trimmed.contains("BEGIN RSA PUBLIC KEY")
        val cleaned = trimmed
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("-----BEGIN RSA PUBLIC KEY-----", "")
            .replace("-----END RSA PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        val der = base64Decoder.decode(cleaned)
        val factory = KeyFactory.getInstance("RSA")
        return if (isPkcs1) {
            parsePkcs1RsaPublicKey(der, factory)
        } else {
            runCatching { factory.generatePublic(X509EncodedKeySpec(der)) as RSAPublicKey }
                .getOrElse { parsePkcs1RsaPublicKey(der, factory) }
        }
    }

    /**
     * Minimal ASN.1 DER parser for PKCS#1 `RSAPublicKey ::= SEQUENCE { modulus INTEGER, publicExponent INTEGER }`.
     */
    private fun parsePkcs1RsaPublicKey(der: ByteArray, factory: KeyFactory): RSAPublicKey {
        var pos = 0
        fun readLength(): Int {
            val b = der[pos++].toInt() and 0xFF
            if (b < 0x80) return b
            val count = b and 0x7F
            var len = 0
            repeat(count) {
                len = (len shl 8) or (der[pos++].toInt() and 0xFF)
            }
            return len
        }
        require(der[pos++].toInt() == 0x30) { "Expected ASN.1 SEQUENCE for PKCS#1 RSA public key" }
        readLength()
        require(der[pos++].toInt() == 0x02) { "Expected ASN.1 INTEGER for RSA modulus" }
        val modLen = readLength()
        val modBytes = der.copyOfRange(pos, pos + modLen)
        pos += modLen
        require(der[pos++].toInt() == 0x02) { "Expected ASN.1 INTEGER for RSA exponent" }
        val expLen = readLength()
        val expBytes = der.copyOfRange(pos, pos + expLen)
        val spec = RSAPublicKeySpec(BigInteger(1, modBytes), BigInteger(1, expBytes))
        return factory.generatePublic(spec) as RSAPublicKey
    }

    private fun toFixedLengthUnsignedBytes(value: BigInteger, targetLen: Int): ByteArray {
        val raw = value.toByteArray()
        val stripped = if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        return when {
            stripped.size == targetLen -> stripped
            stripped.size < targetLen -> ByteArray(targetLen).also { dst ->
                System.arraycopy(stripped, 0, dst, targetLen - stripped.size, stripped.size)
            }
            else -> stripped.copyOfRange(stripped.size - targetLen, stripped.size)
        }
    }

    private fun normalizeAesKey(key: ByteArray): ByteArray = when {
        key.size == 16 || key.size == 24 || key.size == 32 -> key
        key.size < 16 -> ByteArray(16).also { System.arraycopy(key, 0, it, 0, key.size) }
        key.size < 24 -> ByteArray(24).also { System.arraycopy(key, 0, it, 0, key.size) }
        key.size < 32 -> ByteArray(32).also { System.arraycopy(key, 0, it, 0, key.size) }
        else -> key.copyOf(32)
    }

    private fun normalizeIv(iv: ByteArray?, size: Int): ByteArray {
        if (iv == null || iv.isEmpty()) return ByteArray(size)
        if (iv.size == size) return iv
        return ByteArray(size).also { dst ->
            System.arraycopy(iv, 0, dst, 0, minOf(iv.size, size))
        }
    }

    private fun normalizeAesMode(mode: String): String {
        val upper = mode.trim().uppercase(Locale.ROOT)
        return when {
            upper.contains("ECB") -> "ECB"
            upper.contains("CTR") -> "CTR"
            upper.contains("CFB") -> "CFB"
            upper.contains("OFB") -> "OFB"
            upper.contains("GCM") -> "GCM"
            else -> "CBC"
        }
    }

    private fun normalizePadding(padding: String): String {
        val upper = padding.trim().uppercase(Locale.ROOT).replace("-", "").replace("_", "")
        return when {
            upper.contains("NOPAD") || upper == "NONE" -> "NOPADDING"
            upper.contains("ZERO") -> "ZEROPADDING"
            upper.contains("ISO10126") -> "ISO10126"
            upper.contains("ISO97971") -> "ISO97971"
            else -> "PKCS7"
        }
    }

    private fun padZero(data: ByteArray): ByteArray {
        val rem = data.size % 16
        if (rem == 0) return data
        return data.copyOf(data.size + (16 - rem))
    }

    private fun unpadZero(data: ByteArray): ByteArray {
        var end = data.size
        while (end > 0 && data[end - 1] == 0.toByte()) {
            end--
        }
        return data.copyOf(end)
    }

    private fun padIso97971(data: ByteArray): ByteArray {
        val padLen = 16 - (data.size % 16)
        val out = ByteArray(data.size + padLen)
        System.arraycopy(data, 0, out, 0, data.size)
        out[data.size] = 0x80.toByte()
        return out
    }

    private fun unpadIso97971(data: ByteArray): ByteArray {
        var idx = data.size - 1
        while (idx >= 0 && data[idx] == 0.toByte()) idx--
        if (idx >= 0 && data[idx] == 0x80.toByte()) {
            return data.copyOf(idx)
        }
        return data
    }

    private fun decodeBase64(b64: String): ByteArray {
        if (b64.isEmpty()) return ByteArray(0)
        return base64Decoder.decode(b64.replace(Regex("\\s+"), ""))
    }

    private companion object {
        const val MAX_INFLATE_BYTES: Int = 8 * 1024 * 1024
    }
}
