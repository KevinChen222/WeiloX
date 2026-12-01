package com.amplayer.navidrome.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CustomAvatarValidationTest {
    @Test
    fun `crop is centered on both axes and never enlarges a small image`() {
        val landscape = CustomAvatarValidation.target(4000, 3000)
        val portrait = CustomAvatarValidation.target(3000, 4000)
        assertEquals(512, landscape.side)
        assertEquals(85, landscape.left)
        assertEquals(0, landscape.top)
        assertEquals(512, portrait.side)
        assertEquals(0, portrait.left)
        assertEquals(85, portrait.top)
        assertEquals(24, CustomAvatarValidation.target(24, 51).side)
        assertEquals(2048, CustomAvatarValidation.target(30_000, 32).width)
    }

    @Test
    fun `invalid or excessive dimensions are rejected before decode`() {
        for ((width, height) in listOf(0 to 1, 1 to -1, 40_000 to 20, 20_000 to 20_000, Int.MAX_VALUE to Int.MAX_VALUE)) {
            assertThrows(InvalidAvatar::class.java) { CustomAvatarValidation.target(width, height) }
        }
    }

    @Test
    fun `stream copy rejects empty input and preserves bytes`() {
        val output = ByteArrayOutputStream()
        assertThrows(InvalidAvatar::class.java) {
            runBlocking { CustomAvatarValidation.copyImage(byteArrayOf().inputStream(), output) }
        }
        val bytes = byteArrayOf(1, 2, 3)
        runBlocking { CustomAvatarValidation.copyImage(bytes.inputStream(), output) }
        assertArrayEquals(bytes, output.toByteArray())
    }

    @Test
    fun `unknown length stream cannot write beyond size limit`() {
        val source = object : InputStream() {
            override fun read(): Int = error("Expected a buffered read")
            override fun read(bytes: ByteArray, offset: Int, length: Int) = length
        }
        var written = 0L
        val sink = object : OutputStream() {
            override fun write(value: Int) = error("Expected a buffered write")
            override fun write(bytes: ByteArray, offset: Int, length: Int) { written += length }
        }
        assertThrows(InvalidAvatar::class.java) { runBlocking { CustomAvatarValidation.copyImage(source, sink) } }
        assertEquals(CustomAvatarValidation.MAX_INPUT_BYTES, written)
    }
}
