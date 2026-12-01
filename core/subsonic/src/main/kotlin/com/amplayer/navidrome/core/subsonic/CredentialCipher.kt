package com.amplayer.navidrome.core.subsonic

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts and decrypts server credentials before persisting them in DataStore.
 */
interface CredentialCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String
}

/**
 * Production [CredentialCipher] backed by Android Keystore AES-256-GCM.
 */
class AndroidKeystoreCredentialCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : CredentialCipher {

    override fun encrypt(plaintext: String): String {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encryptedBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return formatCiphertext(iv, encryptedBytes)
    }

    override fun decrypt(ciphertext: String): String {
        val (iv, encryptedBytes) = parseCiphertext(ciphertext)
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val plaintextBytes = cipher.doFinal(encryptedBytes)
        return plaintextBytes.toString(Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey = synchronized(KEY_LOCK) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER,
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "amplayer_subsonic_credential_aes_gcm_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val AES_KEY_SIZE_BITS = 256
        const val GCM_TAG_LENGTH_BITS = 128
        val KEY_LOCK = Any()
    }
}

/**
 * Pure-JVM AES-256-GCM [CredentialCipher] for unit tests running outside Android Keystore.
 */
class AesGcmJvmCredentialCipher(
    keyBytes: ByteArray = generateRandomAesKey(),
) : CredentialCipher {
    private val secretKey: SecretKey = SecretKeySpec(keyBytes.copyOf(), "AES")
    private val secureRandom = SecureRandom()

    override fun encrypt(plaintext: String): String {
        val iv = ByteArray(GCM_IV_LENGTH_BYTES).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val encryptedBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return formatCiphertext(iv, encryptedBytes)
    }

    override fun decrypt(ciphertext: String): String {
        val (iv, encryptedBytes) = parseCiphertext(ciphertext)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val plaintextBytes = cipher.doFinal(encryptedBytes)
        return plaintextBytes.toString(Charsets.UTF_8)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128

        fun generateRandomAesKey(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
    }
}

private const val CIPHERTEXT_PREFIX = "v1"

private fun formatCiphertext(iv: ByteArray, encryptedBytes: ByteArray): String {
    val encoder = Base64.getEncoder()
    return "$CIPHERTEXT_PREFIX:${encoder.encodeToString(iv)}:${encoder.encodeToString(encryptedBytes)}"
}

private fun parseCiphertext(ciphertext: String): Pair<ByteArray, ByteArray> {
    val parts = ciphertext.split(':')
    require(parts.size == 3 && parts[0] == CIPHERTEXT_PREFIX) {
        "Invalid encrypted credential payload format"
    }
    val decoder = Base64.getDecoder()
    return decoder.decode(parts[1]) to decoder.decode(parts[2])
}
