package dev.pinkerton.shmhub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UserProfileTest {
    private fun data(vararg records: JSONObject) = JSONObject().put("data", JSONArray(records.toList()))
    private fun user() = JSONObject("""{"user_id":42,"gid":5,"full_name":"Пример","login":"demo","block":0,
        "phone":"+000","partner_id":45,"balance":"100.05","bonus":0,"discount":0,"credit":50,
        "can_overdraft":1,"comment":"тест","created":"2025-01-03","last_login":"2025-02-01",
        "settings":{"partner":{"income_percent":0},"forecast":{"last_check_date":"2025-02-02"},
        "auto_payments":{"enabled":false,"withdraw":{"max_amount":0},"last_payment":{"date":"2025-01-30"}},
        "other":[{"api_key":"private-example","accessToken":"private-example","password":"private-example"}]}}""")

    @Test fun matchesWebFieldsAndDoesNotExposeTokens() {
        val profile = loadUserProfile(42) { endpoint, query ->
            val filter = JSONObject(query.getValue("filter"))
            if (endpoint != Endpoint.GROUPS) assertEquals(42, filter.getInt("user_id"))
            when (endpoint) {
                Endpoint.USERS -> data(user())
                Endpoint.GROUPS -> {
                    assertEquals(5, filter.getInt("gid"))
                    data(JSONObject("""{"gid":5,"name":"Группа 5"}"""))
                }
                Endpoint.ACCOUNTS -> data(
                    JSONObject("""{"user_id":42,"type":"login","login":"demo","primary":1}"""),
                    JSONObject("""{"user_id":42,"type":"token","login":"private-example"}"""),
                    JSONObject("""{"user_id":74,"type":"login","login":"foreign"}"""))
                else -> error("Непредусмотренный маршрут")
            }
        }
        assertEquals("Группа 5", profile.group)
        assertEquals(45L, profile.agent)
        assertEquals("0", profile.percent)
        assertEquals("Нет", profile.blocked)
        assertEquals("Да", profile.unlimited)
        assertEquals("Отключены", profile.automatic)
        assertEquals("0 ₽", profile.limit)
        assertEquals("2025-02-02", profile.dates.toMap()["Прогноз оплаты"])
        assertEquals("2025-01-30", profile.dates.toMap()["Дата автоплатежа"])
        assertEquals(2, profile.accounts!!.size)
        assertEquals("Логин · основной", profile.accounts.first().label)
        assertEquals("Скрыто", profile.accounts.last().login)
        assertFalse(profile.settings!!.contains("private-example"))
        assertTrue(profile.settings.contains("income_percent"))
    }

    @Test fun unavailableAccountsDoNotLookEmpty() {
        val row = user().put("settings", JSONObject().put("padding", "x".repeat(900))
            .put("partner", JSONObject().put("income_percent", 12)).toString())
        val profile = loadUserProfile(42) { endpoint, _ ->
            if (endpoint == Endpoint.USERS) data(row) else throw ConnectionIssue.Failure("Нет прав")
        }
        assertNull(profile.accounts)
        assertEquals("12", profile.percent)
        assertEquals("Включены", profile.automatic)
        assertEquals("Без ограничения", profile.limit)
    }

    @Test fun wrongOrMissingOwnerCannotOpen() {
        for (invalid in listOf(data(), data(user()), data(user(), user()))) {
            assertThrows(ConnectionIssue.Failure::class.java) {
                loadUserProfile(2) { _, _ -> invalid }
            }
        }
        assertThrows(ConnectionIssue.Failure::class.java) {
            readResponse(ReadQuery(ReadSection.STORAGE, "user_id", "9"), data(user()))
        }
    }

    @Test fun expiredLoginIsNotSilenced() {
        assertThrows(ConnectionIssue.SignIn::class.java) {
            loadUserProfile(42) { endpoint, _ ->
                if (endpoint == Endpoint.USERS) data(user()) else throw ConnectionIssue.SignIn()
            }
        }
    }
}
