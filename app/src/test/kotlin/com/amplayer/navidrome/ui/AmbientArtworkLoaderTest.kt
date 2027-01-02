package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AmbientArtworkLoaderTest {

    private class FakeBitmap(
        val id: String,
        val width: Int,
        val height: Int,
        val isHardware: Boolean,
        var isRecycled: Boolean = false,
    )

    private fun convert(
        source: FakeBitmap,
        copyToSoftware: (FakeBitmap) -> FakeBitmap? = {
            FakeBitmap(id = "${it.id}-soft", width = it.width, height = it.height, isHardware = false)
        },
        scaleTo64: (FakeBitmap) -> FakeBitmap = {
            if (it.isHardware) {
                throw IllegalArgumentException("Software rendering doesn't support hardware bitmaps")
            }
            FakeBitmap(id = "${it.id}-64", width = 64, height = 64, isHardware = false)
        },
    ): FakeBitmap? = convertToAmbientBitmap64(
        source = source,
        isRecycled = { it.isRecycled },
        width = { it.width },
        height = { it.height },
        isHardware = { it.isHardware },
        copyToSoftware = copyToSoftware,
        scaleTo64 = scaleTo64,
        recycle = { it.isRecycled = true },
    )

    @Test
    fun `hardware non-64x64 bitmap copies to software before scaling, recycles temp copy, and keeps source intact`() {
        val hw400 = FakeBitmap(id = "grid400", width = 400, height = 400, isHardware = true)
        var intermediateCopy: FakeBitmap? = null
        var scaledInput: FakeBitmap? = null

        val result = convert(
            source = hw400,
            copyToSoftware = {
                FakeBitmap(id = "soft400", width = it.width, height = it.height, isHardware = false).also { copy ->
                    intermediateCopy = copy
                }
            },
            scaleTo64 = { input ->
                scaledInput = input
                if (input.isHardware) {
                    throw IllegalArgumentException("Software rendering doesn't support hardware bitmaps")
                }
                FakeBitmap(id = "soft64", width = 64, height = 64, isHardware = false)
            },
        )

        assertEquals("soft64", result?.id)
        assertEquals(64, result?.width)
        assertEquals(64, result?.height)
        assertFalse("Returned 64x64 bitmap must be software", result!!.isHardware)
        assertFalse("Returned 64x64 bitmap must not be recycled", result.isRecycled)
        assertSame("scaleTo64 must receive intermediate software copy", intermediateCopy, scaledInput)
        assertTrue("Intermediate software copy must be recycled", intermediateCopy!!.isRecycled)
        assertFalse("Caller-owned hardware bitmap must never be recycled", hw400.isRecycled)
    }

    @Test
    fun `hardware 64x64 bitmap copies to software without scaling and does not recycle returned copy or source`() {
        val hw64 = FakeBitmap(id = "hw64", width = 64, height = 64, isHardware = true)
        var scaleCalls = 0
        val soft64 = FakeBitmap(id = "soft64", width = 64, height = 64, isHardware = false)

        val result = convert(
            source = hw64,
            copyToSoftware = { soft64 },
            scaleTo64 = {
                scaleCalls += 1
                FakeBitmap(id = "unexpected", width = 64, height = 64, isHardware = false)
            },
        )

        assertSame(soft64, result)
        assertEquals(0, scaleCalls)
        assertFalse("Returned software copy must not be recycled", soft64.isRecycled)
        assertFalse("Caller-owned hardware bitmap must never be recycled", hw64.isRecycled)
    }

    @Test
    fun `software non-64x64 bitmap scales directly without extra copy and leaves source unrecycled`() {
        val sw240 = FakeBitmap(id = "thumb240", width = 240, height = 240, isHardware = false)
        var copyCalls = 0

        val result = convert(
            source = sw240,
            copyToSoftware = {
                copyCalls += 1
                FakeBitmap(id = "unexpected-copy", width = it.width, height = it.height, isHardware = false)
            },
        )

        assertEquals(0, copyCalls)
        assertEquals(64, result?.width)
        assertEquals(64, result?.height)
        assertFalse(result!!.isRecycled)
        assertFalse("Caller-owned software bitmap must never be recycled", sw240.isRecycled)
    }

    @Test
    fun `software 64x64 bitmap returns source directly without copy, scale, or recycle`() {
        val sw64 = FakeBitmap(id = "ambient64", width = 64, height = 64, isHardware = false)
        var copyCalls = 0
        var scaleCalls = 0

        val result = convert(
            source = sw64,
            copyToSoftware = {
                copyCalls += 1
                null
            },
            scaleTo64 = {
                scaleCalls += 1
                FakeBitmap(id = "unexpected", width = 64, height = 64, isHardware = false)
            },
        )

        assertSame(sw64, result)
        assertEquals(0, copyCalls)
        assertEquals(0, scaleCalls)
        assertFalse(sw64.isRecycled)
    }

    @Test
    fun `invalid bitmaps and copy failures return null gracefully without recycling caller bitmap`() {
        val recycled = FakeBitmap(id = "recycled", width = 400, height = 400, isHardware = true, isRecycled = true)
        val zeroWidth = FakeBitmap(id = "zeroW", width = 0, height = 400, isHardware = true)
        val zeroHeight = FakeBitmap(id = "zeroH", width = 400, height = 0, isHardware = false)
        val negativeDim = FakeBitmap(id = "neg", width = -8, height = 64, isHardware = false)
        val hwCopyNull = FakeBitmap(id = "hwNullCopy", width = 400, height = 400, isHardware = true)
        val invalidCopy = FakeBitmap(id = "invalidCopy", width = 0, height = 400, isHardware = false)
        val hwInvalidCopy = FakeBitmap(id = "hwInvalidCopy", width = 400, height = 400, isHardware = true)

        var scaleCalls = 0
        val failIfScaled: (FakeBitmap) -> FakeBitmap = {
            scaleCalls += 1
            FakeBitmap(id = "unexpected", width = 64, height = 64, isHardware = false)
        }

        assertNull(convert(recycled, scaleTo64 = failIfScaled))
        assertNull(convert(zeroWidth, scaleTo64 = failIfScaled))
        assertNull(convert(zeroHeight, scaleTo64 = failIfScaled))
        assertNull(convert(negativeDim, scaleTo64 = failIfScaled))
        assertNull(convert(hwCopyNull, copyToSoftware = { null }, scaleTo64 = failIfScaled))
        assertNull(convert(hwInvalidCopy, copyToSoftware = { invalidCopy }, scaleTo64 = failIfScaled))

        assertEquals(0, scaleCalls)
        assertTrue("Invalid temporary copy must still be recycled", invalidCopy.isRecycled)
        assertFalse(zeroWidth.isRecycled)
        assertFalse(zeroHeight.isRecycled)
        assertFalse(negativeDim.isRecycled)
        assertFalse(hwCopyNull.isRecycled)
        assertFalse(hwInvalidCopy.isRecycled)
    }

    @Test
    fun `scale failure on hardware bitmap still recycles intermediate software copy and leaves source intact`() {
        val hw640 = FakeBitmap(id = "detail640", width = 640, height = 640, isHardware = true)
        val tempSoft = FakeBitmap(id = "tempSoft640", width = 640, height = 640, isHardware = false)

        val thrown = runCatching {
            convert(
                source = hw640,
                copyToSoftware = { tempSoft },
                scaleTo64 = { throw IllegalStateException("scale failed") },
            )
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertTrue("Intermediate software copy must be recycled even when scaling throws", tempSoft.isRecycled)
        assertFalse("Caller-owned hardware bitmap must never be recycled", hw640.isRecycled)
    }

    @Test
    fun `resolveAmbientBitmap64WithFallback isolates single tier failure and hits subsequent cached tier`() = runTest {
        val visited = mutableListOf<CoverArtTier>()
        var fallbackCalled = false

        val result = resolveAmbientBitmap64WithFallback(
            tryTierFromCache = { tier ->
                visited += tier
                when (tier) {
                    CoverArtTier.THUMBNAIL_240 -> null
                    CoverArtTier.GRID_400 -> throw IllegalArgumentException("Software rendering doesn't support hardware bitmaps")
                    CoverArtTier.DETAIL_640 -> "detail-640-soft-64"
                    else -> null
                }
            },
            decodeFallbackAmbient64 = {
                fallbackCalled = true
                "ambient-fallback-64"
            },
        )

        assertEquals("detail-640-soft-64", result)
        assertEquals(
            listOf(CoverArtTier.THUMBNAIL_240, CoverArtTier.GRID_400, CoverArtTier.DETAIL_640),
            visited,
        )
        assertFalse("Fallback decode should not run once a later tier succeeds", fallbackCalled)
    }

    @Test
    fun `resolveAmbientBitmap64WithFallback falls back to AMBIENT_64 decode when cached tiers throw or miss`() = runTest {
        val visited = mutableListOf<CoverArtTier>()
        var fallbackCalls = 0

        val result = resolveAmbientBitmap64WithFallback(
            tryTierFromCache = { tier ->
                visited += tier
                when (tier) {
                    CoverArtTier.GRID_400 -> throw IllegalArgumentException("hardware bitmap error")
                    CoverArtTier.DETAIL_640 -> throw RuntimeException("corrupt cache entry")
                    else -> null
                }
            },
            decodeFallbackAmbient64 = {
                fallbackCalls += 1
                "ambient-64-decoded"
            },
        )

        assertEquals("ambient-64-decoded", result)
        assertEquals(AmbientSourceTiers, visited)
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun `resolveAmbientBitmap64WithFallback returns null when fallback decode also throws non-cancellation exception`() = runTest {
        val result = resolveAmbientBitmap64WithFallback<String>(
            tryTierFromCache = { throw IllegalArgumentException("tier boom") },
            decodeFallbackAmbient64 = { throw IllegalStateException("network/decode failure") },
        )

        assertNull(result)
    }

    @Test
    fun `resolveAmbientBitmap64WithFallback rethrows CancellationException from tier lookup without continuing`() = runTest {
        val visited = mutableListOf<CoverArtTier>()
        var fallbackCalled = false

        try {
            resolveAmbientBitmap64WithFallback<String>(
                tryTierFromCache = { tier ->
                    visited += tier
                    if (tier == CoverArtTier.GRID_400) {
                        throw CancellationException("cancelled during tier lookup")
                    }
                    null
                },
                decodeFallbackAmbient64 = {
                    fallbackCalled = true
                    "unreachable"
                },
            )
            fail("Expected CancellationException to be rethrown")
        } catch (expected: CancellationException) {
            assertEquals("cancelled during tier lookup", expected.message)
        }

        assertEquals(listOf(CoverArtTier.THUMBNAIL_240, CoverArtTier.GRID_400), visited)
        assertFalse("Fallback decode must not run after CancellationException", fallbackCalled)
    }

    @Test
    fun `resolveAmbientBitmap64WithFallback rethrows CancellationException from fallback decode`() = runTest {
        try {
            resolveAmbientBitmap64WithFallback<String>(
                tryTierFromCache = { null },
                decodeFallbackAmbient64 = { throw CancellationException("cancelled during fallback decode") },
            )
            fail("Expected CancellationException to be rethrown")
        } catch (expected: CancellationException) {
            assertEquals("cancelled during fallback decode", expected.message)
        }
    }
}
