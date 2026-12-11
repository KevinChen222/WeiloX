package com.amplayer.navidrome.core.pluginruntime.bridge

import java.security.KeyPairGenerator
import java.util.Base64
import javax.crypto.Cipher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginCryptoAndCheerioBridgeTest {

    private val crypto = PluginCryptoBridge()
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    @Test
    fun `hash and hmac match standard vectors`() {
        val helloB64 = encoder.encodeToString("hello".toByteArray())
        val md5Hex = decoder.decode(crypto.hashBase64("MD5", helloB64)).joinToString("") { "%02x".format(it) }
        assertEquals("5d41402abc4b2a76b9719d911017c592", md5Hex)

        val sha256Hex = decoder.decode(crypto.hashBase64("SHA256", helloB64)).joinToString("") { "%02x".format(it) }
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", sha256Hex)

        val keyB64 = encoder.encodeToString("key".toByteArray())
        val msgB64 = encoder.encodeToString("The quick brown fox jumps over the lazy dog".toByteArray())
        val hmacSha256Hex = decoder.decode(crypto.hmacBase64("HmacSHA256", msgB64, keyB64))
            .joinToString("") { "%02x".format(it) }
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8", hmacSha256Hex)
    }

    @Test
    fun `aes supports cbc ecb ctr with pkcs7 nopadding and zeropadding`() {
        val keyB64 = encoder.encodeToString("0123456789abcdef".toByteArray())
        val ivB64 = encoder.encodeToString("fedcba9876543210".toByteArray())
        val plain = "Synthetic audio payload 12345!"
        val plainB64 = encoder.encodeToString(plain.toByteArray())

        for (mode in listOf("CBC", "ECB", "CTR")) {
            val enc = crypto.aesCryptBase64(true, plainB64, keyB64, ivB64, mode, "PKCS7")
            val dec = crypto.aesCryptBase64(false, enc, keyB64, ivB64, mode, "PKCS7")
            assertEquals(plain, decoder.decode(dec).toString(Charsets.UTF_8))
        }

        // ZeroPadding roundtrip
        val zpEnc = crypto.aesCryptBase64(true, plainB64, keyB64, ivB64, "CBC", "ZEROPADDING")
        val zpDec = crypto.aesCryptBase64(false, zpEnc, keyB64, ivB64, "CBC", "ZEROPADDING")
        assertEquals(plain, decoder.decode(zpDec).toString(Charsets.UTF_8))

        // Block-aligned NoPadding roundtrip
        val aligned = "0123456789ABCDEF"
        val alignedB64 = encoder.encodeToString(aligned.toByteArray())
        val npEnc = crypto.aesCryptBase64(true, alignedB64, keyB64, null, "ECB", "NOPADDING")
        val npDec = crypto.aesCryptBase64(false, npEnc, keyB64, null, "ECB", "NOPADDING")
        assertEquals(aligned, decoder.decode(npDec).toString(Charsets.UTF_8))
    }

    @Test
    fun `rsa public encryption and zlib compression roundtrip`() {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }
        val pair = kpg.generateKeyPair()
        val pem = buildString {
            appendLine("-----BEGIN PUBLIC KEY-----")
            appendLine(encoder.encodeToString(pair.public.encoded))
            appendLine("-----END PUBLIC KEY-----")
        }

        val secret = "test-session-key"
        val encB64 = crypto.rsaPublicEncryptBase64(
            dataBase64 = encoder.encodeToString(secret.toByteArray()),
            publicKeyPem = pem,
            padding = "PKCS1",
        )
        val decCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.DECRYPT_MODE, pair.private)
        }
        val decrypted = decCipher.doFinal(decoder.decode(encB64)).toString(Charsets.UTF_8)
        assertEquals(secret, decrypted)

        // Zlib deflate / inflate
        val payload = "Repeatable lyric text ".repeat(50)
        val deflated = crypto.zlibDeflateBase64(encoder.encodeToString(payload.toByteArray()))
        val inflated = crypto.zlibInflateBase64(deflated)
        assertEquals(payload, decoder.decode(inflated).toString(Charsets.UTF_8))
    }

    @Test
    fun `cheerio bridge parses html selectors attributes and traversal via jsoup`() {
        val bridge = PluginCheerioBridge()
        val html = """
            <div class="list">
              <article class="track" data-id="t1"><a href="https://media.example/1">Song One</a></article>
              <article class="track active" data-id="t2"><a href="https://media.example/2">Song Two</a></article>
            </div>
        """.trimIndent()

        val loadRes = Json.parseToJsonElement(
            bridge.executeJson("""{"op":"load","html":${Json.encodeToString(kotlinx.serialization.serializer<String>(), html)}}"""),
        ).jsonObject
        val docId = loadRes["docId"]!!.jsonPrimitive.content.toInt()

        val selRes = Json.parseToJsonElement(
            bridge.executeJson("""{"op":"select","docId":$docId,"selector":"article.track"}"""),
        ).jsonObject
        val ids = selRes["nodeIds"]!!.jsonArray.map { it.jsonPrimitive.content.toInt() }
        assertEquals(2, ids.size)

        val attrRes = Json.parseToJsonElement(
            bridge.executeJson("""{"op":"attr","docId":$docId,"nodeIds":[${ids[1]}],"arg":"data-id"}"""),
        ).jsonObject
        assertEquals("t2", attrRes["text"]!!.jsonPrimitive.content)

        val classRes = Json.parseToJsonElement(
            bridge.executeJson("""{"op":"hasClass","docId":$docId,"nodeIds":[${ids[1]}],"arg":"active"}"""),
        ).jsonObject
        assertTrue(classRes["flag"]!!.jsonPrimitive.content.toBoolean())
    }
}
