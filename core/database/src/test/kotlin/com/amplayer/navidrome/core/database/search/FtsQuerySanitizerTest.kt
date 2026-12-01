package com.amplayer.navidrome.core.database.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FtsQuerySanitizerTest {

    @Test
    fun `empty or punctuation-only input returns null for FTS query`() {
        assertNull(FtsQuerySanitizer.toFtsMatchQuery(""))
        assertNull(FtsQuerySanitizer.toFtsMatchQuery("   "))
        assertNull(FtsQuerySanitizer.toFtsMatchQuery("\"*^():-+!@#\$%&/"))
    }

    @Test
    fun `sanitizes FTS4 metacharacters and appends prefix wildcards`() {
        assertEquals(
            "pink* floyd* dark* side*",
            FtsQuerySanitizer.toFtsMatchQuery("Pink Floyd: \"Dark\" (Side)*"),
        )
        assertEquals(
            "ac* dc* 100*",
            FtsQuerySanitizer.toFtsMatchQuery("AC/DC - 100%"),
        )
    }

    @Test
    fun `lowercases FTS4 boolean keywords so OR NOT AND NEAR cannot crash MATCH`() {
        assertEquals(
            "or* not* and* near*",
            FtsQuerySanitizer.toFtsMatchQuery("OR NOT AND NEAR"),
        )
    }

    @Test
    fun `preserves CJK and Japanese tokens in FTS query and detects CJK`() {
        assertEquals("周杰伦* 七里香*", FtsQuerySanitizer.toFtsMatchQuery("周杰伦 七里香"))
        assertEquals("宇多田ヒカル* first* love*", FtsQuerySanitizer.toFtsMatchQuery("宇多田ヒカル First Love"))
        assertTrue(FtsQuerySanitizer.containsCjk("周杰伦"))
        assertTrue(FtsQuerySanitizer.containsCjk("宇多田ヒカル"))
        assertTrue(FtsQuerySanitizer.containsCjk("日本の音楽"))
        assertFalse(FtsQuerySanitizer.containsCjk("Pink Floyd 1973"))
    }

    @Test
    fun `escapes SQL LIKE metacharacters safely`() {
        assertNull(FtsQuerySanitizer.toLikePattern("   "))
        assertEquals("%100\\%\\_mix\\\\live%", FtsQuerySanitizer.toLikePattern("  100%_mix\\live  "))
        assertEquals("%杰伦%", FtsQuerySanitizer.toLikePattern("杰伦"))
    }
}
