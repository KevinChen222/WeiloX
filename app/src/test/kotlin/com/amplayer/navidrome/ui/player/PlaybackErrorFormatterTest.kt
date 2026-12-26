package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackErrorFormatterTest {

    @Test
    fun mapsCommonAndFallbackMedia3ErrorCodesToFriendlyResources() {
        assertEquals(R.string.playback_banner_error_io_generic, resolvePlaybackErrorStringRes("ERROR_CODE_IO_UNSPECIFIED"))
        assertEquals(R.string.playback_banner_error_io_file_not_found, resolvePlaybackErrorStringRes("ERROR_CODE_IO_FILE_NOT_FOUND"))
        assertEquals(R.string.playback_banner_error_io_no_permission, resolvePlaybackErrorStringRes("ERROR_CODE_IO_NO_PERMISSION"))
        assertEquals(R.string.playback_banner_error_io_read_range, resolvePlaybackErrorStringRes("ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE"))
        assertEquals(R.string.playback_banner_error_network_failed, resolvePlaybackErrorStringRes("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        assertEquals(R.string.playback_banner_error_timeout, resolvePlaybackErrorStringRes("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT"))
        assertEquals(R.string.playback_banner_error_timeout, resolvePlaybackErrorStringRes("ERROR_CODE_TIMEOUT"))
        assertEquals(R.string.playback_banner_error_http_error, resolvePlaybackErrorStringRes("ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertEquals(R.string.playback_banner_error_format_unsupported, resolvePlaybackErrorStringRes("ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED"))
        assertEquals(R.string.playback_banner_error_format_malformed, resolvePlaybackErrorStringRes("ERROR_CODE_PARSING_CONTAINER_MALFORMED"))
        assertEquals(R.string.playback_banner_error_decoder_failed, resolvePlaybackErrorStringRes("ERROR_CODE_DECODING_FAILED"))
        assertEquals(R.string.playback_banner_error_audio_output_failed, resolvePlaybackErrorStringRes("ERROR_CODE_AUDIO_TRACK_INIT_FAILED"))
        assertEquals(R.string.playback_banner_error_sacd_encrypted, resolvePlaybackErrorStringRes("ERROR_CODE_SACD_ENCRYPTED"))
        assertEquals(R.string.playback_banner_error_drm_failed, resolvePlaybackErrorStringRes("ERROR_CODE_DRM_SYSTEM_ERROR"))
        assertEquals(R.string.playback_banner_error_generic, resolvePlaybackErrorStringRes("ERROR_CODE_UNSPECIFIED"))
        assertEquals(R.string.playback_banner_error_generic, resolvePlaybackErrorStringRes("ERROR_CODE_FUTURE_UNKNOWN_9999"))
    }

    @Test
    fun preservesAlreadyLocalizedHumanReadableMessages() {
        val localized = "Network connection unavailable. Check your connection and retry (2001)."
        assertNull(resolvePlaybackErrorStringRes(localized))
        assertEquals(localized, formatPlaybackErrorMessage(localized) { "mapped:$it" })
        assertNull(resolvePlaybackErrorStringRes("   "))
    }

    @Test
    fun formatPlaybackErrorMessageReplacesRawEnumTokens() {
        val formatted = formatPlaybackErrorMessage("ERROR_CODE_IO_UNSPECIFIED") { resId ->
            assertEquals(R.string.playback_banner_error_io_generic, resId)
            "Unable to read the audio file or stream. Please try again."
        }
        assertFalse(formatted.contains("ERROR_CODE_"))
        assertTrue(formatted.isNotBlank())
    }

    @Test
    fun bilingualPlaybackErrorStringsExistAndAlignBetweenEnglishAndChinese() {
        val en = parseStringXml("src/main/res/values/strings_playback_errors.xml")
        val zh = parseStringXml("src/main/res/values-zh-rCN/strings_playback_errors.xml")
        assertTrue("Expected playback error strings in EN", en.isNotEmpty())
        assertEquals("EN and zh-rCN playback error keys must match", en.keys, zh.keys)
        en.forEach { (key, value) ->
            assertTrue("EN $key must be non-blank", value.isNotBlank())
            assertFalse("EN $key must not contain raw ERROR_CODE", value.contains("ERROR_CODE_"))
            assertNotNull("zh-rCN $key must exist", zh[key])
            assertTrue("zh-rCN $key must be non-blank", zh.getValue(key).isNotBlank())
        }
    }

    private fun parseStringXml(relativePath: String): Map<String, String> {
        val file = listOf(File(relativePath), File("app/$relativePath")).first { it.isFile }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val key = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
            out[key] = node.textContent
        }
        return out
    }
}
