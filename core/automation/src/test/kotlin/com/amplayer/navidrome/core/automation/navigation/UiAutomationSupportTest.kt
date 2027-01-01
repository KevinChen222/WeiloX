package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiAutomationSupportTest {

    private fun snapshotAt(page: String): UiHostSnapshot =
        UiHostSnapshot(revision = 1L, currentPage = page, currentTab = "library")

    @Test
    fun `page wait resolves expected from page extra`() {
        val met = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = null,
            extras = mapOf("page" to "  library.albums  "),
            snapshot = snapshotAt("library.albums"),
            inspection = null,
        )
        assertTrue(met.met)
        assertEquals("library.albums", met.expected)
        assertEquals("library.albums", met.actual)

        val notMet = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = null,
            extras = mapOf("page" to "library.artists"),
            snapshot = snapshotAt("library.albums"),
            inspection = null,
        )
        assertFalse(notMet.met)
        assertEquals("library.artists", notMet.expected)
        assertEquals("library.albums", notMet.actual)
    }

    @Test
    fun `page wait resolves expected from expected extra`() {
        val met = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = null,
            extras = mapOf("expected" to "library.albums"),
            snapshot = snapshotAt("library.albums"),
            inspection = null,
        )
        assertTrue(met.met)
        assertEquals("library.albums", met.expected)
        assertEquals("library.albums", met.actual)

        val notMet = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = null,
            extras = mapOf("expected" to "home"),
            snapshot = snapshotAt("library.albums"),
            inspection = null,
        )
        assertFalse(notMet.met)
        assertEquals("home", notMet.expected)
        assertEquals("library.albums", notMet.actual)
    }

    @Test
    fun `page wait resolves expected from value extra`() {
        val met = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = null,
            extras = mapOf("value" to "library.albums"),
            snapshot = snapshotAt("library.albums"),
            inspection = null,
        )
        assertTrue(met.met)
        assertEquals("library.albums", met.expected)
        assertEquals("library.albums", met.actual)
    }

    @Test
    fun `page wait resolves expected from targetId when extras omit page keys`() {
        val met = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = " library.albums ",
            extras = emptyMap(),
            snapshot = snapshotAt("library.albums"),
            inspection = null,
        )
        assertTrue(met.met)
        assertEquals("library.albums", met.expected)
        assertEquals("library.albums", met.actual)
    }

    @Test
    fun `page wait follows precedence page then expected then value then targetId and skips blanks`() {
        val pageWins = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = "from.target",
            extras = mapOf(
                "page" to "from.page",
                "expected" to "from.expected",
                "value" to "from.value",
            ),
            snapshot = snapshotAt("from.page"),
            inspection = null,
        )
        assertTrue(pageWins.met)
        assertEquals("from.page", pageWins.expected)

        val expectedWinsOverValueAndTarget = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = "from.target",
            extras = mapOf(
                "page" to "   ",
                "expected" to "from.expected",
                "value" to "from.value",
            ),
            snapshot = snapshotAt("from.expected"),
            inspection = null,
        )
        assertTrue(expectedWinsOverValueAndTarget.met)
        assertEquals("from.expected", expectedWinsOverValueAndTarget.expected)

        val valueWinsOverTarget = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = "from.target",
            extras = mapOf(
                "page" to "",
                "expected" to "  ",
                "value" to "from.value",
            ),
            snapshot = snapshotAt("from.value"),
            inspection = null,
        )
        assertTrue(valueWinsOverTarget.met)
        assertEquals("from.value", valueWinsOverTarget.expected)

        val targetUsedWhenExtrasBlank = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = "from.target",
            extras = mapOf(
                "page" to "",
                "expected" to " ",
                "value" to "\t",
            ),
            snapshot = snapshotAt("from.target"),
            inspection = null,
        )
        assertTrue(targetUsedWhenExtrasBlank.met)
        assertEquals("from.target", targetUsedWhenExtrasBlank.expected)

        val allBlank = UiAutomationSupport.evaluateWaitCondition(
            condition = "page",
            targetId = "   ",
            extras = mapOf("page" to "", "expected" to " ", "value" to ""),
            snapshot = snapshotAt("library.albums"),
            inspection = null,
        )
        assertFalse(allBlank.met)
        assertEquals("", allBlank.expected)
        assertEquals("library.albums", allBlank.actual)
    }

    @Test
    fun `checked and selected wait conditions support expected and value fallback with true default`() {
        val checkedFalse = UiTargetInspection(found = true, visible = true, checked = false, selected = false)

        val checkedViaExpected = UiAutomationSupport.evaluateWaitCondition(
            condition = "checked",
            targetId = "toggle.a",
            extras = mapOf("expected" to "FALSE", "value" to "true"),
            snapshot = snapshotAt("settings"),
            inspection = checkedFalse,
        )
        assertTrue(checkedViaExpected.met)
        assertEquals("false", checkedViaExpected.expected)

        val checkedViaValueFallback = UiAutomationSupport.evaluateWaitCondition(
            condition = "checked",
            targetId = "toggle.a",
            extras = mapOf("expected" to "  ", "value" to "false"),
            snapshot = snapshotAt("settings"),
            inspection = checkedFalse,
        )
        assertTrue(checkedViaValueFallback.met)
        assertEquals("false", checkedViaValueFallback.expected)

        val selectedDefaultTrue = UiAutomationSupport.evaluateWaitCondition(
            condition = "selected",
            targetId = "tab.a",
            extras = mapOf("expected" to " "),
            snapshot = snapshotAt("settings"),
            inspection = checkedFalse,
        )
        assertFalse(selectedDefaultTrue.met)
        assertEquals("true", selectedDefaultTrue.expected)
        assertEquals("false", selectedDefaultTrue.actual)

        val selectedViaValue = UiAutomationSupport.evaluateWaitCondition(
            condition = "selected",
            targetId = "tab.a",
            extras = mapOf("value" to "false"),
            snapshot = snapshotAt("settings"),
            inspection = checkedFalse,
        )
        assertTrue(selectedViaValue.met)
        assertEquals("false", selectedViaValue.expected)
    }
}
