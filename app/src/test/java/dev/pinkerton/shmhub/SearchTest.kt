package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SearchTest {
    private fun filter(query: ReadQuery) = JSONObject(query.parameters().getValue("filter"))
    private fun user(id: Long) = ShmUser(id, "", null, false)

    @Test fun textFiltersMatchFragmentsAndEscapeWildcards() {
        for (section in ReadSection.entries.filter { it.paged }) {
            for (field in section.filters.keys.filterNot { section.numeric(it) }) {
                val query = ReadQuery(section, field, "a_b%")
                val criteria = filter(query)
                val container = criteria.optJSONObject("settings") ?: criteria.optJSONObject("event") ?: criteria
                val upper = section in listOf(ReadSection.JOBS, ReadSection.ARCHIVE) && field == "name"
                val expected = if (upper) """%A\_B\%%""" else """%a\_b\%%"""
                assertEquals(expected, container.getJSONObject(field).getString("-like"))
            }
        }
        assertFalse(ReadSection.PROMO.numeric("id"))
        assertTrue(ReadSection.PROMO.numeric("user_id"))
        assertEquals("12", filter(ReadQuery(ReadSection.PROMO, "user_id", "12")).getString("user_id"))
    }

    @Test fun statusesTravelWithEveryPage() {
        for ((section, status) in listOf(ReadSection.ARCHIVE to "SKIPPED", ReadSection.JOBS to "NEW",
            ReadSection.SERVICES to "BLOCK")) {
            val query = ReadQuery(section, "user_id", "17", status = status)
            for (offset in listOf(0, 25)) {
                val params = query.copy(offset = offset).parameters()
                assertEquals(offset.toString(), params["offset"])
                val where = JSONObject(params.getValue("filter"))
                assertEquals(status, where.getString("status"))
                assertEquals("17", where.getString("user_id"))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReadQuery(ReadSection.SERVICES, status = "UNKNOWN").parameters()
        }
        assertEquals("0", ReadQuery(ReadSection.CATALOG).parameters()["limit"])
        assertEquals("0", ReadQuery(ReadSection.EVENTS).parameters()["limit"])
    }

    @Test fun numericIdDoesNotSearchText() {
        profilePage("12", 0) { endpoint, params ->
            assertEquals(Endpoint.USERS, endpoint)
            assertEquals("12", JSONObject(params.getValue("filter")).getString("user_id"))
            Batch(emptyList(), 0)
        }
    }

    @Test fun textPageKeepsAllAccountMatchesWithoutDuplicateProfiles() {
        val page = profilePage("test", 25) { endpoint, params ->
            when (endpoint) {
                Endpoint.ACCOUNTS -> Batch(listOf(user(3), user(3), user(1)), 3)
                Endpoint.USERS -> {
                    assertEquals("25", params["offset"])
                    val any = JSONObject(params.getValue("filter")).getJSONArray("-or")
                    assertEquals("%test%", any.getJSONObject(0).getJSONObject("full_name").getString("-like"))
                    assertEquals(2, any.getJSONObject(2).getJSONObject("user_id").getJSONArray("-in").length())
                    Batch(listOf(user(3)), 26)
                }
                else -> error("Повторный вызов поиска без поддержки страниц")
            }
        }
        assertEquals(26, page.total)
    }

    @Test fun pageCanCrossAccountIdRanges() {
        val accounts = (1L..201L).map(::user)
        val results = profilePage("a", 125) { endpoint, params ->
            val start = params.getValue("offset").toInt()
            val limit = params.getValue("limit").toInt()
            when (endpoint) {
                Endpoint.ACCOUNTS -> Batch(accounts.drop(start).take(limit), accounts.size)
                Endpoint.USERS -> {
                    val filter = JSONObject(params.getValue("filter"))
                    val range = filter.getJSONArray("-and").getJSONObject(0).getJSONObject("user_id")
                    val matches = if (range.has(">=")) {
                        assertEquals(52, range.getInt(">="))
                        (201L downTo 72L).map(::user)
                    } else {
                        assertEquals(52, range.getInt("<"))
                        (51L downTo 1L).map(::user)
                    }
                    Batch(matches.drop(start).take(limit), matches.size)
                }
                else -> error("Неверный маршрут")
            }
        }
        assertEquals(181, results.total)
        assertEquals((76L downTo 72L).toList() + (51L downTo 32L).toList(), results.rows.map { it.id })
    }
}
