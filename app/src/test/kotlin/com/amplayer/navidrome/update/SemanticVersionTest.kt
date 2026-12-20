package com.amplayer.navidrome.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticVersionTest {

    @Test
    fun `parses optional v prefix, core versions, prerelease identifiers, and build metadata`() {
        val stable = SemanticVersion.parse("v2.0.63")
        assertNotNull(stable)
        assertEquals(2, stable!!.major)
        assertEquals(0, stable.minor)
        assertEquals(63, stable.patch)
        assertFalse(stable.isPrerelease)
        assertEquals("2.0.63", stable.rawNormalized)

        val upperV = SemanticVersion.parse("V2.0.64-beta.2+build.9")
        assertNotNull(upperV)
        assertTrue(upperV!!.isPrerelease)
        assertEquals("build.9", upperV.buildMetadata)
        assertEquals("2.0.64-beta.2", upperV.rawNormalized)

        val twoPart = SemanticVersion.parse("2.1")
        assertNotNull(twoPart)
        assertEquals(SemanticVersion.parse("2.1.0"), twoPart!!.copy(rawNormalized = "2.1.0"))
        assertEquals(0, twoPart.compareTo(SemanticVersion.parse("2.1.0")!!))
    }

    @Test
    fun `enforces strict SemVer precedence chain across stable, rc, beta, alpha, and older versions`() {
        val orderedAscending = listOf(
            "2.0.62",
            "v2.0.63",
            "2.0.64-alpha.1",
            "2.0.64-alpha.2",
            "2.0.64-beta.1",
            "2.0.64-beta.2",
            "2.0.64-beta.10",
            "2.0.64-rc.1",
            "2.0.64-rc.2",
            "2.0.64",
            "v2.0.65",
            "2.1.0",
            "3.0.0-alpha.1",
            "3.0.0",
        ).map { requireNotNull(SemanticVersion.parse(it)) { "Failed to parse $it" } }

        for (i in orderedAscending.indices) {
            for (j in i + 1 until orderedAscending.size) {
                assertTrue(
                    "Expected ${orderedAscending[j]} > ${orderedAscending[i]}",
                    orderedAscending[j].isNewerThan(orderedAscending[i]),
                )
                assertFalse(
                    "Expected ${orderedAscending[i]} NOT newer than ${orderedAscending[j]}",
                    orderedAscending[i].isNewerThan(orderedAscending[j]),
                )
            }
            assertFalse(
                "Same version must never be newer than itself: ${orderedAscending[i]}",
                orderedAscending[i].isNewerThan(orderedAscending[i]),
            )
        }
    }

    @Test
    fun `handles compact alphanumeric prerelease suffixes and ignores build metadata in precedence`() {
        val beta2 = SemanticVersion.parse("2.0.64-beta2")!!
        val beta10 = SemanticVersion.parse("2.0.64-beta10")!!
        val betaDot2 = SemanticVersion.parse("2.0.64-beta.2")!!
        assertTrue(beta10.isNewerThan(beta2))
        assertEquals(0, beta2.compareTo(betaDot2))

        val buildA = SemanticVersion.parse("2.0.64+sha.aaa")!!
        val buildB = SemanticVersion.parse("2.0.64+sha.bbb")!!
        assertEquals(0, buildA.compareTo(buildB))
        assertFalse(buildB.isNewerThan(buildA))
    }

    @Test
    fun `rejects blank and malformed version strings`() {
        assertNull(SemanticVersion.parse(null))
        assertNull(SemanticVersion.parse(""))
        assertNull(SemanticVersion.parse("   "))
        assertNull(SemanticVersion.parse("release"))
        assertNull(SemanticVersion.parse("v2"))
        assertNull(SemanticVersion.parse("2.0.64-"))
        assertNull(SemanticVersion.parse("2.a.3"))
    }
}
