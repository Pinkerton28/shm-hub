package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibraryNavigationTest {
    private val local = ReadQuery(ReadSection.TEMPLATES)

    @Test fun allTemplatesAndPartialSearch() {
        assertEquals(mapOf("limit" to "0"), local.parameters())
        val rows = JSONArray()
        repeat(60) { index ->
            val name = if (index >= 54) "folder/partner_$index" else "other_$index"
            rows.put(JSONObject().put("id", name).put("data", "partner"))
        }
        val list = readResponse(local, JSONObject().put("data", rows)).rows
        assertEquals(60, list.size)
        assertEquals(6, list.count { it.matchesSearch(local.section, " PaRTner ") })
        assertEquals(1, list.count { it.matchesSearch(local.section, "partner_59") })
        assertEquals(60, list.count { it.matchesSearch(local.section, "") })
        assertFalse(ReadRow("test", "partner").matchesSearch(local.section, "partner"))
    }

    @Test fun existingRequestDoesNotReplaceLoadingScreen() {
        val link = ReadQuery(ReadSection.WITHDRAWALS, "user_id", "42")
        val nav = SectionNavigation(link)
        val current = nav.current
        nav.open(link, false)
        assertSame(current, nav.current)
    }

    @Test fun keepsOnlyNavigationWhenReturning() {
        val nav = SectionNavigation(local)
        nav.current.changeTerm("partner")
        val position = nav.current.position
        nav.open(ReadQuery(ReadSection.VERSIONS), true)
        assertEquals("", nav.current.term)
        assertTrue(nav.back())
        assertSame(position, nav.current.position)
        assertEquals("partner", nav.current.term)
        nav.open(ReadQuery(ReadSection.MARKET), false)
        nav.current.changeTerm("folder")
        nav.open(ReadQuery(ReadSection.MARKET, path = "folder"), true)
        assertTrue(nav.back())
        assertEquals("folder", nav.current.term)
        nav.open(local, false)
        assertSame(position, nav.current.position)
        nav.current.changeTerm("")
        assertNotSame(position, nav.current.position)
        nav.reset()
        assertFalse(nav.back())
        nav.open(ReadQuery(ReadSection.MARKET), false)
        assertEquals("", nav.current.term)
    }
}
